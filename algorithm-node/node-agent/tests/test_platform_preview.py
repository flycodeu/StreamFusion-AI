from uuid import uuid4

import pytest
from pydantic import SecretStr

from app.tasks import platform_preview as preview
from app.tasks.zlm_bridge import LocalMediaRuntime


@pytest.mark.django_db
@pytest.mark.parametrize("mode", ["ON_DEMAND", "ALWAYS"])
def test_signed_viewer_receives_a_new_address_and_reads_runtime_media(
    client, settings, monkeypatch, mode
):
    token = "preview-test-" + "x" * 32
    settings.NODE = settings.NODE.model_copy(update={"platform_preview_token": SecretStr(token)})
    calls = []

    class Runtime:
        def __init__(self, _settings):
            pass

        def acquire_preview_lease(self, run_id, **kwargs):
            calls.append(("acquire", run_id, kwargs["viewer_id"]))
            return {
                "mode": mode,
                "publishBaseUrl": "rtsp://127.0.0.1:8554/actual-app",
                "app": "actual-app",
                "streamId": "actual-stream",
            }

        def release_preview_lease(self, run_id, viewer_id):
            calls.append(("release", run_id, viewer_id))

    monkeypatch.setattr(preview, "RuntimeClient", Runtime)
    monkeypatch.setattr(
        preview,
        "resolve_local_media_runtime",
        lambda _: LocalMediaRuntime("127.0.0.1", 8080, False, 8554, "", "ffmpeg"),
    )

    def wait_online(_media, app, stream, **_kwargs):
        calls.append(("ready", app, stream))
        return True

    def negotiate(_media, app, stream, _sdp):
        calls.append(("negotiate", app, stream))
        return "v=0\r\n", "/index/api/delete_webrtc?id=test"

    monkeypatch.setattr(preview, "wait_stream_online", wait_online)
    monkeypatch.setattr(preview, "open_platform_viewer", negotiate)
    monkeypatch.setattr(
        preview, "close_platform_viewer", lambda _, resource: calls.append(("close", resource))
    )
    run_id = str(uuid4())
    viewer = "a" * 64
    path = f"/internal/platform/v1/runs/{run_id}/preview/{viewer}/"
    auth = {"HTTP_AUTHORIZATION": f"Bearer {token}"}
    assert client.post(path, {"sdp": "v=0"}, content_type="application/json").status_code == 403
    lease = client.post(path, **auth)
    assert lease.status_code == 200
    assert lease.json()["mode"] == mode
    playback = lease.json()["playbackUrl"]
    runtime_viewer = playback.rstrip("/").split("/")[-2]
    assert calls == [("acquire", run_id, runtime_viewer)]
    assert (
        client.post(
            playback, {"kind": "raw", "sdp": "v=0"}, content_type="application/json", **auth
        ).status_code
        == 403
    )
    opened = client.post(playback, {"sdp": "v=0"}, content_type="application/json", **auth)
    assert opened.status_code == 200
    assert opened.json() == {"type": "answer", "sdp": "v=0\r\n"}
    assert client.put(path, **auth).status_code == 200
    assert client.delete(path, **auth).status_code == 200
    assert client.put(path, **auth).status_code == 409
    assert calls == [
        ("acquire", run_id, runtime_viewer),
        ("ready", "actual-app", "actual-stream"),
        ("negotiate", "actual-app", "actual-stream"),
        ("acquire", run_id, runtime_viewer),
        ("close", "/index/api/delete_webrtc?id=test"),
        ("release", run_id, runtime_viewer),
    ]
    assert (
        client.post(playback, {"sdp": "v=0"}, content_type="application/json", **auth).status_code
        == 409
    )
    second = client.post(path, **auth)
    assert second.status_code == 200
    assert second.json()["playbackUrl"] != playback
    assert (
        client.post(playback, {"sdp": "v=0"}, content_type="application/json", **auth).status_code
        == 409
    )
    assert client.delete(path, **auth).status_code == 200
