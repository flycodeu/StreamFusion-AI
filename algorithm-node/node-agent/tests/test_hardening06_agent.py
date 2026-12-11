"""Regression tests for ALGO-DEV-01 / ARCH-HARDENING-06 node-agent fixes."""

from __future__ import annotations

import json
import os
import time
from pathlib import Path
from unittest.mock import Mock
from uuid import uuid4

import pytest
from django.core.files.uploadedfile import SimpleUploadedFile
from django.urls import reverse
from jsonschema import Draft202012Validator, FormatChecker

from app.accounts.models import NodeUser
from app.config.settings import Settings
from app.event_records import harvester as harvester_mod
from app.platform.transport.client import PlatformClient
from app.tasks.local.crypto import encrypt_source
from app.tasks.local.models import LocalTask
from app.tasks.local.upload import cleanup_unreferenced_uploaded_videos
from app.tasks.zlm_bridge import resolve_local_media_runtime


def test_harvester_quarantines_poison_event_after_max_retries() -> None:
    harvester_mod._POISON_COUNTS.clear()
    bad_eid = str(uuid4())
    rt = Mock()
    rt.list_pending_events.return_value = [{"eventId": "not-a-uuid"}]
    cfg = Settings(_env_file=None, platform_url="", s3_host="")

    # Missing/invalid UUID without string match won't fail unless UUID-like invalid payload is fed.
    bad_delivery = {
        "eventId": bad_eid,
        "assignmentId": "",
        "taskVersion": 0,
        "runId": "r1",
        "bindingId": "b1",
        "scenarioCode": "fire_detect",
    }
    rt.list_pending_events.return_value = [bad_delivery]

    for _ in range(2):
        assert harvester_mod.harvest_runtime_events(cfg, rt, upload_images=False) == 0
        rt.ack_event.assert_not_called()

    # 3rd consecutive failure quarantines the poison delivery via ack_event.
    assert harvester_mod.harvest_runtime_events(cfg, rt, upload_images=False) == 0
    rt.ack_event.assert_called_once_with(bad_eid)
    harvester_mod._POISON_COUNTS.clear()


@pytest.mark.django_db
def test_uploaded_video_deleted_on_replace_delete_and_aged_gc(
    client: object, settings: object, tmp_path: Path, monkeypatch: pytest.MonkeyPatch
) -> None:
    node_cfg = Settings(_env_file=None, work_dir=tmp_path, platform_url="", s3_host="")
    settings.NODE = node_cfg  # type: ignore[attr-defined]
    NodeUser.objects.create_superuser("admin", password="AdminPass123")
    assert client.login(username="admin", password="AdminPass123")  # type: ignore[attr-defined]

    monkeypatch.setattr(
        "app.tasks.local.views.RuntimeClient.probe_source",
        lambda *_a, **_k: {"width": 640, "height": 360},
    )
    monkeypatch.setattr(
        "app.tasks.local.supervisor.stop_local_task",
        lambda *_a, **_k: True,
    )

    # 1. Upload two videos.
    up1 = client.post(  # type: ignore[attr-defined]
        reverse("api_local_tasks_upload"),
        {"file": SimpleUploadedFile("clip1.mp4", b"video-one", content_type="video/mp4")},
    )
    assert up1.status_code == 201
    path1 = Path(up1.json()["filePath"])
    assert path1.is_file()

    up2 = client.post(  # type: ignore[attr-defined]
        reverse("api_local_tasks_upload"),
        {"file": SimpleUploadedFile("clip2.mp4", b"video-two", content_type="video/mp4")},
    )
    assert up2.status_code == 201
    path2 = Path(up2.json()["filePath"])
    assert path2.is_file()

    # Create two tasks sharing path1 first, verify replacing one spares path1.
    task_a = LocalTask.objects.create(
        name="Task A",
        source_type="FILE",
        source_display="clip1.mp4",
        source_encrypted=encrypt_source(node_cfg, str(path1)),
        config_json="{}",
    )
    task_b = LocalTask.objects.create(
        name="Task B",
        source_type="FILE",
        source_display="clip1.mp4",
        source_encrypted=encrypt_source(node_cfg, str(path1)),
        config_json="{}",
    )
    update_res = client.put(  # type: ignore[attr-defined]
        reverse("api_local_task_detail", kwargs={"task_id": task_a.id}),
        data=json.dumps(
            {
                "name": "Task A Updated",
                "version": task_a.version,
                "sourceUrl": str(path2),
                "config": {"scenarios": [{"scenarioCode": "helmet_missing"}]},
            }
        ),
        content_type="application/json",
    )
    assert update_res.status_code == 200
    assert path1.is_file()  # still referenced by task_b

    # Replacing task_b's source drops the last reference to path1 -> deleted automatically.
    update_b = client.put(  # type: ignore[attr-defined]
        reverse("api_local_task_detail", kwargs={"task_id": task_b.id}),
        data=json.dumps(
            {
                "name": "Task B RTSP",
                "version": task_b.version,
                "sourceUrl": "rtsp://192.168.1.20/stream",
                "config": {"scenarios": [{"scenarioCode": "helmet_missing"}]},
            }
        ),
        content_type="application/json",
    )
    assert update_b.status_code == 200
    assert not path1.exists()

    # Deleting task_a deletes unreferenced path2.
    del_res = client.delete(reverse("api_local_task_detail", kwargs={"task_id": task_a.id}))  # type: ignore[attr-defined]
    assert del_res.status_code == 200
    assert not path2.exists()

    # 2. Periodic GC spares fresh orphan (< min_age_seconds) and cleans aged orphan.
    upload_dir = tmp_path / "uploaded-videos"
    fresh_orphan = upload_dir / ("a" * 32 + ".mp4")
    aged_orphan = upload_dir / ("b" * 32 + ".mp4")
    fresh_orphan.write_bytes(b"fresh")
    aged_orphan.write_bytes(b"old")
    old_ts = time.time() - 7200.0
    os.utime(aged_orphan, (old_ts, old_ts))

    removed = cleanup_unreferenced_uploaded_videos(node_cfg, min_age_seconds=3600.0)
    assert removed == 1
    assert not aged_orphan.exists()
    assert fresh_orphan.is_file()


def test_remote_zlm_uses_configured_rtsp_port(tmp_path: Path) -> None:
    cfg = Settings(
        _env_file=None,
        work_dir=tmp_path,
        zlm_host="10.20.30.40",
        zlm_http_port=8080,
        zlm_rtsp_port=18554,
        ffmpeg_bin=Path(__file__),
    )
    media = resolve_local_media_runtime(cfg)
    assert media.rtsp_port == 18554
    assert media.push_base_url == "rtsp://10.20.30.40:18554/algo-preview"


def test_platform_client_register_uses_task_spec_2_2_schema(tmp_path: Path) -> None:
    cfg = Settings(
        _env_file=None,
        work_dir=tmp_path,
        platform_url="http://127.0.0.1:8070",
        node_id="edge-01",
        node_name="Edge 01",
        platform_token="x" * 32,
        scenarios={"helmet_missing": "standard-2"},
    )
    pc = PlatformClient(cfg)
    captured: list[tuple[str, object]] = []
    pc.request = lambda path, body=None: (captured.append((path, body)), b"{}")[1]  # type: ignore[method-assign]
    pc.register()
    assert len(captured) == 1
    path, payload = captured[0]
    assert path == "/nodes/register"
    assert isinstance(payload, dict)
    assert payload["taskSpecVersions"] == ["2.2"]

    schema = json.loads(
        (
            Path(__file__).resolve().parents[3]
            / "contracts"
            / "schemas"
            / "node-task-requests.schema.json"
        ).read_bytes()
    )
    Draft202012Validator(schema, format_checker=FormatChecker()).validate(payload)
