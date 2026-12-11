from __future__ import annotations

import json
import threading
from http.server import BaseHTTPRequestHandler, HTTPServer
from pathlib import Path
from unittest.mock import Mock
from uuid import uuid4

import pytest
from django.urls import reverse

from app.accounts.models import NodeUser
from app.config.settings import Settings
from app.supervision.runtime_client import RuntimeClient, RuntimeRejected, RuntimeUnavailable
from app.tasks.zlm_bridge import (
    APP_NAME,
    MediaBridgeError,
    exchange_webrtc_sdp,
    resolve_local_media_runtime,
    wait_stream_online,
)


def _settings(tmp_path: Path, **extra: object) -> Settings:
    return Settings(
        _env_file=None,
        work_dir=tmp_path,
        platform_url="",
        s3_host="",
        **extra,
    )


def _make_fake_ffmpeg(tmp_path: Path) -> Path:
    exe = tmp_path / ("ffmpeg.exe" if Path("C:/Windows").exists() else "ffmpeg")
    exe.write_bytes(b"stub")
    return exe


def test_resolve_local_media_runtime_and_zlm_http_bridge(tmp_path: Path) -> None:
    fake_ffmpeg = _make_fake_ffmpeg(tmp_path)
    zlm_ini = tmp_path / "config.ini"
    zlm_ini.write_text(
        "[http]\nport=8088\n[rtsp]\nport=8554\n[api]\nsecret=zlm-secret\n",
        encoding="utf-8",
    )
    cfg = _settings(
        tmp_path,
        zlm_host="127.0.0.1",
        zlm_ini=zlm_ini,
        ffmpeg_bin=fake_ffmpeg,
    )
    media = resolve_local_media_runtime(cfg)
    assert media.rtsp_port == 8554
    assert media.http_port == 8088
    assert media.secret == "zlm-secret"
    assert media.push_base_url == "rtsp://127.0.0.1:8554/algo-preview"

    missing_ini_cfg = _settings(tmp_path, zlm_host="10.0.0.2", ffmpeg_bin=fake_ffmpeg)
    with pytest.raises(MediaBridgeError) as exc_info:
        resolve_local_media_runtime(missing_ini_cfg)
    assert exc_info.value.code == "ZLM_NOT_CONFIGURED"

    calls: list[str] = []

    class _ZlmHandler(BaseHTTPRequestHandler):
        def log_message(self, format: str, *args: object) -> None:
            return

        def do_GET(self) -> None:
            calls.append(self.path)
            payload = {"code": 0, "online": len(calls) >= 2}
            raw = json.dumps(payload).encode("utf-8")
            self.send_response(200)
            self.send_header("Content-Type", "application/json")
            self.send_header("Content-Length", str(len(raw)))
            self.end_headers()
            self.wfile.write(raw)

        def do_POST(self) -> None:
            length = int(self.headers.get("Content-Length") or "0")
            offer = self.rfile.read(length).decode("utf-8")
            assert "v=0" in offer
            assert f"app={APP_NAME}" in self.path
            raw = json.dumps({"code": 0, "type": "answer", "sdp": "v=0\r\ns=answer\r\n"}).encode(
                "utf-8"
            )
            self.send_response(200)
            self.send_header("Content-Type", "application/json")
            self.send_header("Content-Length", str(len(raw)))
            self.end_headers()
            self.wfile.write(raw)

    server = HTTPServer(("127.0.0.1", 0), _ZlmHandler)
    port = server.server_address[1]
    thread = threading.Thread(target=server.serve_forever, daemon=True)
    thread.start()
    try:
        zlm_ini.write_text(
            f"[http]\nport={port}\n[rtsp]\nport=8554\n[api]\nsecret=zlm-secret\n",
            encoding="utf-8",
        )
        live_media = resolve_local_media_runtime(cfg)
        assert wait_stream_online(live_media, APP_NAME, "run-123", timeout=2.0) is True
        answer = exchange_webrtc_sdp(live_media, APP_NAME, "run-123", "v=0\r\ns=offer\r\n")
        assert answer == {"type": "answer", "sdp": "v=0\r\ns=answer\r\n"}
    finally:
        server.shutdown()
        server.server_close()


@pytest.mark.django_db
def test_preview_lease_proxy_and_zlm_resolution(
    client, settings, tmp_path: Path, monkeypatch: pytest.MonkeyPatch
) -> None:
    fake_ffmpeg = _make_fake_ffmpeg(tmp_path)
    zlm_ini = tmp_path / "config.ini"
    zlm_ini.write_text("[http]\nport=8088\n[rtsp]\nport=8554\n", encoding="utf-8")
    settings.NODE = _settings(
        tmp_path,
        zlm_host="127.0.0.1",
        zlm_ini=zlm_ini,
        ffmpeg_bin=fake_ffmpeg,
    )

    run_id = str(uuid4())
    lease_url = reverse("api_run_preview_lease", args=[run_id])
    release_url = reverse("api_run_preview_release", args=[run_id, "viewer-1"])

    assert client.post(lease_url, data="{}", content_type="application/json").status_code == 401
    assert client.delete(release_url).status_code == 401

    NodeUser.objects.create_user("viewer", password="viewPass123")
    assert client.login(username="viewer", password="viewPass123")

    assert (
        client.post(
            lease_url,
            data=json.dumps({"viewerId": "bad id with spaces"}),
            content_type="application/json",
        ).status_code
        == 400
    )
    assert (
        client.post(
            lease_url,
            data=json.dumps({"ttlSeconds": 2}),
            content_type="application/json",
        ).status_code
        == 400
    )

    fake_rt = Mock(spec=RuntimeClient)
    fake_rt.acquire_preview_lease.return_value = {
        "runId": run_id,
        "viewerId": "viewer-1",
        "mode": "ON_DEMAND",
        "rawEnabled": True,
        "activeViewers": 1,
        "expiresAt": "2026-12-07T12:00:30Z",
        "app": APP_NAME,
        "streamId": run_id,
        "rawStreamId": f"{run_id}_raw",
    }
    fake_rt.release_preview_lease.return_value = {
        "runId": run_id,
        "viewerId": "viewer-1",
        "activeViewers": 0,
    }
    monkeypatch.setattr("app.tasks.preview_views.RuntimeClient", lambda _s: fake_rt)

    acq = client.post(
        lease_url,
        data=json.dumps({"viewerId": "viewer-1", "ttlSeconds": 30}),
        content_type="application/json",
    )
    assert acq.status_code == 200
    assert acq.json()["viewerId"] == "viewer-1"
    fake_rt.acquire_preview_lease.assert_called_once_with(
        run_id,
        viewer_id="viewer-1",
        ttl_seconds=30.0,
        push_base_url="rtsp://127.0.0.1:8554/algo-preview",
        ffmpeg_bin=str(fake_ffmpeg.resolve()),
    )

    rel = client.delete(release_url)
    assert rel.status_code == 200
    assert rel.json()["activeViewers"] == 0
    fake_rt.release_preview_lease.assert_called_once_with(run_id, "viewer-1")

    fake_rt.acquire_preview_lease.side_effect = RuntimeRejected(409, "视频文件已分析完成")
    conflict = client.post(lease_url, data="{}", content_type="application/json")
    assert conflict.status_code == 409
    assert conflict.json()["code"] == "PREVIEW_CONFLICT"

    fake_rt.acquire_preview_lease.side_effect = RuntimeUnavailable("connection refused")
    assert client.post(lease_url, data="{}", content_type="application/json").status_code == 503

    # Missing ZLM config surfaces ZLM_NOT_CONFIGURED 503 cleanly.
    settings.NODE = _settings(tmp_path, zlm_host="10.1.1.1", ffmpeg_bin=fake_ffmpeg)
    no_zlm = client.post(lease_url, data="{}", content_type="application/json")
    assert no_zlm.status_code == 503
    assert no_zlm.json()["code"] == "ZLM_NOT_CONFIGURED"


@pytest.mark.django_db
def test_preview_webrtc_rbac_and_signaling_proxy(
    client, settings, tmp_path: Path, monkeypatch: pytest.MonkeyPatch
) -> None:
    fake_ffmpeg = _make_fake_ffmpeg(tmp_path)
    zlm_ini = tmp_path / "config.ini"
    zlm_ini.write_text("[http]\nport=8088\n[rtsp]\nport=8554\n", encoding="utf-8")
    settings.NODE = _settings(
        tmp_path,
        zlm_host="127.0.0.1",
        zlm_ini=zlm_ini,
        ffmpeg_bin=fake_ffmpeg,
    )

    run_id = str(uuid4())
    rtc_url = reverse("api_run_preview_webrtc", args=[run_id])

    NodeUser.objects.create_user("viewer", password="viewPass123")
    NodeUser.objects.create_superuser("admin", password="adminPass123")

    assert client.login(username="viewer", password="viewPass123")
    assert (
        client.post(
            rtc_url,
            data=json.dumps({"viewerId": "viewer-1", "sdp": "v=0", "kind": "invalid"}),
            content_type="application/json",
        ).status_code
        == 400
    )
    assert (
        client.post(
            rtc_url,
            data=json.dumps({"viewerId": "viewer-1", "sdp": "v=0", "kind": "raw"}),
            content_type="application/json",
        ).status_code
        == 403
    )
    assert (
        client.post(
            rtc_url,
            data=json.dumps({"viewerId": "viewer-1", "sdp": "invalid", "kind": "annotated"}),
            content_type="application/json",
        ).status_code
        == 400
    )

    fake_rt = Mock(spec=RuntimeClient)
    fake_rt.acquire_preview_lease.return_value = {
        "app": "custom-preview",
        "streamId": "annotated-test",
        "rawStreamId": "raw-test",
    }
    monkeypatch.setattr("app.tasks.preview_views.RuntimeClient", lambda _settings: fake_rt)
    monkeypatch.setattr("app.tasks.preview_views.wait_stream_online", lambda *_a, **_k: False)
    not_ready = client.post(
        rtc_url,
        data=json.dumps({"viewerId": "viewer-1", "sdp": "v=0\r\n", "kind": "annotated"}),
        content_type="application/json",
    )
    assert not_ready.status_code == 503
    assert not_ready.json()["code"] == "PREVIEW_STREAM_NOT_READY"

    monkeypatch.setattr("app.tasks.preview_views.wait_stream_online", lambda *_a, **_k: True)
    mock_exchange = Mock(return_value={"type": "answer", "sdp": "v=0\r\na=sendonly\r\n"})
    monkeypatch.setattr("app.tasks.preview_views.exchange_webrtc_sdp", mock_exchange)

    ok_ann = client.post(
        rtc_url,
        data=json.dumps({"viewerId": "viewer-1", "sdp": "v=0\r\n", "kind": "annotated"}),
        content_type="application/json",
    )
    assert ok_ann.status_code == 200
    assert ok_ann.json()["type"] == "answer"
    assert mock_exchange.call_args.args[1:3] == ("custom-preview", "annotated-test")

    assert client.login(username="admin", password="adminPass123")
    ok_raw = client.post(
        rtc_url,
        data=json.dumps({"viewerId": "viewer-1", "sdp": "v=0\r\n", "kind": "raw"}),
        content_type="application/json",
    )
    assert ok_raw.status_code == 200
    assert mock_exchange.call_args.args[1:3] == ("custom-preview", "raw-test")
