from __future__ import annotations

import hashlib
import json
from datetime import UTC, datetime, timedelta
from pathlib import Path
from unittest.mock import Mock
from uuid import uuid4

import pytest
from django.core.files.uploadedfile import SimpleUploadedFile
from django.urls import reverse

from app.accounts.models import NodeUser
from app.config.settings import Settings
from app.event_records.harvester import harvest_runtime_events
from app.event_records.models import NodeEventRecord
from app.platform.reporting.sender import process_pending_reports
from app.platform.transport.client import PlatformClient
from app.supervision.runtime_client import RuntimeClient, RuntimeRejected, RuntimeUnavailable
from app.tasks.local.crypto import classify_source, decrypt_source, encrypt_source, mask_source
from app.tasks.local.models import LocalTask
from app.tasks.local.spec import (
    build_runtime_spec,
    compute_windows,
    validate_and_normalize_config,
)
from app.tasks.local.supervisor import _next_window_refresh_at, reconcile_local_once
from app.tasks.runs.repository import RunRecord, RunRepository


def _settings(tmp_path: Path) -> Settings:
    return Settings(
        _env_file=None,
        work_dir=tmp_path,
        platform_url="",
        s3_host="",
    )


def _minimal_body(
    *,
    name: str = "东门安全帽",
    source_url: str = "rtsp://admin:super-secret@192.168.1.10/live",
    start_immediately: bool = False,
) -> dict[str, object]:
    return {
        "name": name,
        "sourceUrl": source_url,
        "startImmediately": start_immediately,
        "config": {
            "scenarios": [
                {
                    "scenarioCode": "helmet_missing",
                    "modelCode": "helmet_v1",
                }
            ]
        },
    }


def test_source_crypto_roundtrip_and_mask(tmp_path: Path) -> None:
    cfg = _settings(tmp_path)
    raw = "rtsp://operator:my-pass-123@10.0.0.8:554/Streaming/Channels/101"
    token = encrypt_source(cfg, raw)
    assert "my-pass-123" not in token
    assert decrypt_source(cfg, token) == raw
    assert "my-pass-123" not in mask_source(raw)
    assert classify_source(raw) == "RTSP"
    assert classify_source("/data/sample.mp4") == "FILE"

    tampered = token[:-2] + ("AA" if token[-2:] != "AA" else "BB")
    with pytest.raises(ValueError):
        decrypt_source(cfg, tampered)


def test_spec_defaults_validation_and_windows() -> None:
    cfg = validate_and_normalize_config(
        {"scenarios": [{"scenarioCode": "helmet_missing", "modelCode": "helmet_v1"}]}
    )
    assert cfg["sampling"] == {"mode": "FPS", "value": 1.0}
    assert cfg["schedule"]["mode"] == "CONTINUOUS"
    assert cfg["evidence"]["saveAnnotatedImage"] is True
    assert cfg["evidence"]["saveRawImage"] is False
    legacy = validate_and_normalize_config(
        {
            "evidence": {"saveAnnotatedImage": False, "saveRawImage": True},
            "scenarios": [
                {"scenarioCode": "helmet_missing", "evidence": {"saveAnnotatedImage": False}}
            ],
        }
    )
    assert legacy["evidence"]["saveAnnotatedImage"] is True
    assert legacy["evidence"]["saveRawImage"] is True
    assert legacy["scenarios"][0]["evidence"]["saveAnnotatedImage"] is True
    assert cfg["previewPolicy"] == "ON_DEMAND"
    assert cfg["preview"] == {
        "rawEnabled": False,
        "annotatedMode": "ON_DEMAND",
        "width": 1280,
        "height": 720,
        "outputFps": 10.0,
    }

    with pytest.raises(ValueError):
        validate_and_normalize_config(
            {
                "preview": {"annotatedMode": "ON_DEMAND", "width": 64},
                "scenarios": [{"scenarioCode": "helmet_missing"}],
            }
        )
    with pytest.raises(ValueError):
        validate_and_normalize_config(
            {
                "preview": {"annotatedMode": "INVALID_MODE"},
                "scenarios": [{"scenarioCode": "helmet_missing"}],
            }
        )

    spec, digest = build_runtime_spec(5, "西门", 2, "rtsp://[REDACTED]@10.0.0.2/live", cfg)
    assert spec["taskId"] == "local-5"
    assert spec["scenarios"][0]["modelCode"] == "helmet_v1"
    assert spec["runtime"]["preview"]["annotatedMode"] == "ON_DEMAND"
    assert len(digest) == 64

    now = datetime(2026, 12, 7, 4, 0, tzinfo=UTC)  # 12:00 Asia/Shanghai (Monday=1)
    win_247 = compute_windows(cfg, now_utc=now, horizon_hours=2)
    assert len(win_247) == 1

    cfg["schedule"] = {
        "mode": "PATROL",
        "intervalSeconds": 60,
        "observeSeconds": 20,
        "shifts": [{"days": [1], "start": "11:00", "end": "13:00"}],
    }
    patrol = compute_windows(cfg, now_utc=now, horizon_hours=2)
    assert len(patrol) > 1


@pytest.mark.django_db
def test_local_catalog_uses_runtime_tracking_flags_and_handles_an_older_peer(
    client, settings, tmp_path: Path, monkeypatch: pytest.MonkeyPatch
) -> None:
    settings.NODE = _settings(tmp_path)
    client.force_login(NodeUser.objects.create_user("reader", password="ReadOnly123"))
    url = reverse("api_local_tasks_catalog")
    rt = Mock(spec=RuntimeClient)
    monkeypatch.setattr("app.tasks.local.views.RuntimeClient", lambda _s: rt)
    inventory = {
        "models": [{"code": "m", "name": "test", "scenarios": ["custom", "other", "invalid"]}],
        "scenarioRevisions": {"custom": "standard-1"},
        "scenarioTracking": {"custom": True, "other": False, "invalid": "true", "stale": True},
    }
    rt.capabilities.return_value = inventory
    assert client.get(url).json()["scenarioTracking"] == {"custom": True, "other": False}
    del inventory["scenarioTracking"]
    catalog = client.get(url).json()
    assert catalog["runtimeOnline"] is True
    assert catalog["scenarioTracking"] == {}


@pytest.mark.django_db
def test_local_task_crud_rbac_and_secret_redaction(
    client, settings, tmp_path: Path, monkeypatch: pytest.MonkeyPatch
) -> None:
    settings.NODE = _settings(tmp_path)
    list_url = reverse("api_local_tasks")
    probe_url = reverse("api_local_tasks_probe")

    assert client.get(list_url).status_code == 401

    NodeUser.objects.create_user("viewer", password="viewPass123")
    assert client.login(username="viewer", password="viewPass123")
    assert client.get(list_url).status_code == 200
    assert (
        client.post(
            list_url, data=json.dumps(_minimal_body()), content_type="application/json"
        ).status_code
        == 403
    )

    NodeUser.objects.create_superuser("admin", password="adminPass123")
    assert client.login(username="admin", password="adminPass123")

    fake_rt = Mock(spec=RuntimeClient)
    fake_rt.capabilities.return_value = {
        "models": [{"code": "helmet_v1", "name": "安全帽", "scenarios": ["helmet_missing"]}],
        "scenarioRevisions": {"helmet_missing": "standard-1"},
        "runningTasks": 0,
        "maxTasks": 4,
        "availableSlots": 4,
    }
    fake_rt.probe_source.return_value = {
        "width": 1280,
        "height": 720,
        "codec": "h264",
        "fps": 25.0,
        "isFile": False,
        "imageDataUrl": "data:image/jpeg;base64,abc",
    }
    monkeypatch.setattr("app.tasks.local.views.RuntimeClient", lambda _s: fake_rt)

    created = client.post(
        list_url, data=json.dumps(_minimal_body()), content_type="application/json"
    )
    assert created.status_code == 201
    created_text = created.content.decode("utf-8")
    assert "super-secret" not in created_text
    assert created.json()["item"]["previewMode"] == "ON_DEMAND"
    assert created.json()["item"]["previewRawEnabled"] is False
    task_id = created.json()["item"]["id"]

    # Probe via existing taskId decrypts encrypted source server-side without returning secret.
    probe_resp = client.post(
        probe_url, data=json.dumps({"taskId": task_id}), content_type="application/json"
    )
    assert probe_resp.status_code == 200
    fake_rt.probe_source.assert_called_once_with(
        "rtsp://admin:super-secret@192.168.1.10/live", timeout_seconds=5.0
    )

    # Update with blank sourceUrl preserves encrypted secret.
    detail_url = reverse("api_local_task_detail", args=[task_id])
    upd = client.put(
        detail_url,
        data=json.dumps(
            {
                "name": "东门安全帽-改名",
                "version": 1,
                "sourceUrl": "",
                "config": {"scenarios": [{"scenarioCode": "helmet_missing"}]},
            }
        ),
        content_type="application/json",
    )
    assert upd.status_code == 200
    assert upd.json()["item"]["version"] == 2
    assert (
        decrypt_source(settings.NODE, LocalTask.objects.get(id=task_id).source_encrypted)
        == "rtsp://admin:super-secret@192.168.1.10/live"
    )

    # Delete removes LocalTask cleanly.
    fake_rt.list_runs.return_value = []
    assert client.delete(detail_url).status_code == 200
    assert LocalTask.objects.filter(id=task_id).count() == 0


@pytest.mark.django_db
def test_local_task_capacity_protection_and_start_stop(
    client, settings, tmp_path: Path, monkeypatch: pytest.MonkeyPatch
) -> None:
    settings.NODE = _settings(tmp_path)
    NodeUser.objects.create_superuser("admin", password="adminPass123")
    assert client.login(username="admin", password="adminPass123")

    fake_rt = Mock(spec=RuntimeClient)
    fake_rt.list_runs.return_value = []
    fake_rt.capabilities.return_value = {"runningTasks": 2, "maxTasks": 2, "availableSlots": 0}
    monkeypatch.setattr("app.tasks.local.views.RuntimeClient", lambda _s: fake_rt)
    monkeypatch.setattr("app.tasks.local.supervisor.RuntimeClient", lambda _s: fake_rt)

    created = client.post(
        reverse("api_local_tasks"),
        data=json.dumps(_minimal_body(source_url=str(tmp_path / "a.mp4"))),
        content_type="application/json",
    )
    task_id = created.json()["item"]["id"]
    start_url = reverse("api_local_task_start", args=[task_id])

    full_resp = client.post(start_url)
    assert full_resp.status_code == 503
    assert full_resp.json()["code"] == "CAPACITY_EXCEEDED"
    assert LocalTask.objects.get(id=task_id).desired_state == "STOPPED"
    fake_rt.stop_run.assert_not_called()

    # When runtime itself rejects with 503, also map cleanly to CAPACITY_EXCEEDED.
    fake_rt.capabilities.return_value = {"runningTasks": 1, "maxTasks": 2, "availableSlots": 1}
    fake_rt.start_run.side_effect = RuntimeRejected(503)
    assert client.post(start_url).status_code == 503
    assert LocalTask.objects.get(id=task_id).desired_state == "STOPPED"

    # Normal start succeeds and stop clears running state.
    fake_rt.start_run.side_effect = lambda payload: {
        "runId": payload["runId"],
        "agentInstanceId": "local-test",
        "actualState": "RUNNING",
        "phase": "OBSERVING",
        "pid": 4321,
    }
    ok_start = client.post(start_url)
    assert ok_start.status_code == 200
    active = ok_start.json()["item"]
    assert active["desiredState"] == "RUNNING"
    assert active["actualState"] == "RUNNING"

    fake_rt.list_runs.return_value = [
        {
            "runId": active["runId"],
            "assignmentId": f"local-{task_id}",
            "actualState": "RUNNING",
        }
    ]
    detail_url = reverse("api_local_task_detail", args=[task_id])
    fake_rt.start_run.reset_mock()
    for source in ("", str(tmp_path / "a.mp4")):
        same = client.put(
            detail_url,
            {**_minimal_body(source_url=source), "version": active["version"]},
            content_type="application/json",
        )
        assert same.status_code == 200
        item = same.json()["item"]
        for key in ("version", "runId", "workerPid", "updatedAt", "digest"):
            assert item[key] == active[key]
    fake_rt.start_run.assert_not_called()
    fake_rt.stop_run.assert_not_called()

    changed = client.put(
        detail_url,
        {**_minimal_body(source_url=str(tmp_path / "b.mp4")), "version": active["version"]},
        content_type="application/json",
    )
    assert changed.status_code == 200
    assert changed.json()["item"]["version"] == active["version"] + 1
    assert changed.json()["item"]["runId"] != active["runId"]
    stale = client.put(
        detail_url,
        {**_minimal_body(source_url=str(tmp_path / "a.mp4")), "version": active["version"]},
        content_type="application/json",
    )
    assert stale.status_code == 409
    fake_rt.stop_run.assert_called_once_with(active["runId"])
    fake_rt.start_run.assert_called_once()
    fake_rt.list_runs.return_value[0]["runId"] = changed.json()["item"]["runId"]
    fake_rt.stop_run.reset_mock()
    ok_stop = client.post(reverse("api_local_task_stop", args=[task_id]))
    assert ok_stop.status_code == 200
    assert ok_stop.json()["item"]["desiredState"] == "STOPPED"
    fake_rt.stop_run.assert_called_once()


@pytest.mark.django_db
def test_local_collector_and_platform_init_preserve_local_event_and_run_isolation(
    tmp_path: Path,
) -> None:
    cfg = _settings(tmp_path)
    task = LocalTask.objects.create(
        name="本地样片",
        source_type="FILE",
        source_display="/data/sample.mp4",
        source_encrypted=encrypt_source(cfg, "/data/sample.mp4"),
        version=1,
        desired_state="RUNNING",
        config_json=json.dumps(
            validate_and_normalize_config({"scenarios": [{"scenarioCode": "helmet_missing"}]})
        ),
    )
    runs = RunRepository()
    run_id = str(uuid4())
    runs.upsert(
        RunRecord(
            assignment_id=f"local-{task.id}",
            version=1,
            task_id=f"local-{task.id}",
            epoch=1,
            sha256="a" * 64,
            instance="local-inst",
            run_id=run_id,
            actual_state="RUNNING",
            phase="OBSERVING",
            worker_pid=100,
            lease_until=None,
            last_renewed_at=0.0,
            reason_code=None,
            message=None,
            reported_running=False,
            reported_terminal=False,
            updated_at="2026-12-07T04:00:00Z",
        )
    )
    # Platform RunRepository.initialize must NOT delete local- runs.
    runs.initialize("plat-new-instance")
    assert runs.get(f"local-{task.id}", 1) is not None

    rt_staging = tmp_path / "evidence-staging"
    event_id = str(uuid4())
    img_id = str(uuid4())
    img_path = rt_staging / run_id / event_id / f"{img_id}.jpg"
    img_path.parent.mkdir(parents=True, exist_ok=True)
    img_bytes = b"fake-jpeg-annotated"
    img_path.write_bytes(img_bytes)

    fake_rt = Mock(spec=RuntimeClient)
    fake_rt.list_pending_events.return_value = [
        {
            "eventId": event_id,
            "assignmentId": f"local-{task.id}",
            "taskVersion": 1,
            "runId": run_id,
            "bindingId": "bind-01",
            "scenarioCode": "helmet_missing",
            "subjectKey": "track:1",
            "observedAt": "2026-12-07T04:00:02Z",
            "modelSha256": "b" * 64,
            "confidence": 0.9,
            "reasonCode": "HELMET_NOT_WORN",
            "evidencePolicy": {"saveRawImage": False, "saveAnnotatedImage": True},
            "images": [
                {
                    "imageId": img_id,
                    "kind": "ANNOTATED_IMAGE",
                    "path": str(img_path),
                    "sizeBytes": len(img_bytes),
                    "sha256": hashlib.sha256(img_bytes).hexdigest(),
                }
            ],
            "imageErrors": {},
        }
    ]
    fake_rt.list_runs.return_value = [
        {
            "runId": run_id,
            "agentInstanceId": "local-inst",
            "assignmentId": f"local-{task.id}",
            "taskVersion": 1,
            "actualState": "STOPPED",
            "phase": "COMPLETED",
            "pid": None,
        }
    ]

    reconcile_local_once(cfg, runtime=fake_rt, runs=runs)
    fake_rt.list_pending_events.assert_not_called()
    assert harvest_runtime_events(cfg, fake_rt, upload_images=False) == 1
    fake_rt.ack_event.assert_called_once_with(event_id)

    rec = NodeEventRecord.objects.get(event_id=event_id)
    assert rec.source_type == "LOCAL"
    assert rec.platform_state == "LOCAL_ONLY"

    # File EOF completion flips desired_state back to STOPPED.
    assert LocalTask.objects.get(id=task.id).desired_state == "STOPPED"

    # Platform sender MUST send 0 requests for LOCAL events.
    plat_client = Mock(spec=PlatformClient)
    plat_client.settings = cfg
    assert process_pending_reports(plat_client) == 0
    plat_client.request.assert_not_called()


@pytest.mark.django_db
def test_local_task_video_upload_rbac_validation_and_probe_cleanup(
    client, settings, tmp_path: Path, monkeypatch: pytest.MonkeyPatch
) -> None:
    settings.NODE = _settings(tmp_path)
    upload_url = reverse("api_local_tasks_upload")

    assert client.post(upload_url).status_code == 401

    NodeUser.objects.create_user("viewer", password="viewPass123")
    assert client.login(username="viewer", password="viewPass123")
    assert client.post(upload_url).status_code == 403

    NodeUser.objects.create_superuser("admin", password="adminPass123")
    assert client.login(username="admin", password="adminPass123")

    bad_ext = SimpleUploadedFile("note.txt", b"hello", content_type="text/plain")
    assert client.post(upload_url, {"file": bad_ext}).status_code == 400

    fake_rt = Mock(spec=RuntimeClient)
    fake_rt.probe_source.return_value = {
        "width": 1280,
        "height": 720,
        "codec": "h264",
        "fps": 25.0,
        "isFile": True,
        "imageDataUrl": "data:image/jpeg;base64,ok",
    }
    monkeypatch.setattr("app.tasks.local.views.RuntimeClient", lambda _s: fake_rt)

    good_mp4 = SimpleUploadedFile(
        "sample.mp4", b"\x00\x00\x00\x18ftypmp42", content_type="video/mp4"
    )
    resp = client.post(upload_url, {"file": good_mp4})
    assert resp.status_code == 201
    data = resp.json()
    saved = Path(data["filePath"])
    assert saved.is_file()
    assert saved.parent == (tmp_path / "uploaded-videos").resolve()
    assert data["fileName"] == "sample.mp4"
    assert data["probe"]["width"] == 1280

    # If runtime rejects decoding the uploaded file, agent deletes it cleanly.
    fake_rt.probe_source.side_effect = RuntimeRejected(400)
    bad_mp4 = SimpleUploadedFile("corrupt.mp4", b"not-a-video", content_type="video/mp4")
    rejected = client.post(upload_url, {"file": bad_mp4})
    assert rejected.status_code == 400
    assert len(list((tmp_path / "uploaded-videos").iterdir())) == 1


@pytest.mark.django_db
def test_local_task_spec_v22_symmetry_interval_shutdowns_and_range_streaming(
    client, settings, tmp_path: Path, monkeypatch: pytest.MonkeyPatch
) -> None:
    from jsonschema import Draft202012Validator, FormatChecker

    contracts_dir = Path(__file__).resolve().parents[3] / "contracts"
    schema = json.loads((contracts_dir / "schemas/task-spec-v2.2.schema.json").read_text("utf-8"))
    validator = Draft202012Validator(schema, format_checker=FormatChecker())

    cfg = validate_and_normalize_config(
        {
            "runMode": "SHADOW",
            "loopPlayback": True,
            "previewPolicy": "ON_DEMAND",
            "sampling": {"mode": "FPS", "value": 2},
            "schedule": {
                "mode": "INTERVAL",
                "intervalSeconds": None,
                "observeSeconds": 20,
                "timeoutSeconds": 10,
                "times": ["12:30", "14:00"],
                "shifts": [{"days": [1], "start": "12:00", "end": "15:00"}],
                "shutdowns": [{"start": "2026-12-07T13:45", "end": "2026-12-07T14:30"}],
            },
            "inferenceResolution": {"width": 960, "height": 540},
            "referenceFrame": {"width": 1920, "height": 1080},
            "sourceResolution": {"width": 1920, "height": 1080},
            "evidence": {
                "saveRawImage": True,
                "saveAnnotatedImage": True,
                "preRecordSeconds": 5,
                "postRecordSeconds": 10,
            },
            "scenarios": [
                {
                    "scenarioCode": "fire_detect",
                    "modelCode": "fire_smoke_detect_v3",
                    "confidence": 0.7,
                    "holdSeconds": 2,
                    "cooldownSeconds": 60,
                    "trackFps": 2,
                    "extraParams": {"minBoxPx": 24},
                }
            ],
        }
    )

    file_spec, _ = build_runtime_spec(
        9,
        "样片测试",
        1,
        "sample.mp4",
        cfg,
        source_type="FILE",
        schedule_anchor=datetime(2026, 12, 7, 4, 0, tzinfo=UTC),
    )
    validator.validate(file_spec)
    assert file_spec["schemaVersion"] == "2.2"
    assert file_spec["sourceOrigin"] == "LOCAL_FILE"
    assert file_spec["camera"] is None
    assert file_spec["localSource"]["loopPlayback"] is True
    assert file_spec["localSource"]["streamRef"] == "local-source-9"
    assert file_spec["scenarios"][0]["parameterRevision"] == "standard-2"
    assert file_spec["scenarios"][0]["params"]["minBoxPx"] == 24

    rtsp_spec, _ = build_runtime_spec(10, "东门RTSP", 1, "rtsp://cam/1", cfg, source_type="RTSP")
    validator.validate(rtsp_spec)
    assert rtsp_spec["sourceOrigin"] == "LOCAL_RTSP"
    assert rtsp_spec["localSource"]["loopPlayback"] is False

    # 12:30 fits in shift [12:00, 15:00], whereas 14:00 is excluded by shutdown [13:45, 14:30].
    windows = compute_windows(
        cfg,
        now_utc=datetime(2026, 12, 7, 3, 50, tzinfo=UTC),
        anchor_utc=datetime(2026, 12, 7, 3, 0, tzinfo=UTC),
        horizon_hours=4,
    )
    assert len(windows) == 1
    assert windows[0]["start"] == "2026-12-07T04:30:00Z"
    assert windows[0]["end"] == "2026-12-07T04:30:20Z"

    # Range streaming for uploaded file + path traversal rejection.
    settings.NODE = _settings(tmp_path)
    NodeUser.objects.create_superuser("admin2", password="adminPass123")
    assert client.login(username="admin2", password="adminPass123")

    fake_rt = Mock(spec=RuntimeClient)
    fake_rt.probe_source.return_value = {
        "width": 640,
        "height": 360,
        "codec": "h264",
        "fps": 25.0,
        "isFile": True,
        "imageDataUrl": "data:image/jpeg;base64,ok",
    }
    monkeypatch.setattr("app.tasks.local.views.RuntimeClient", lambda _s: fake_rt)

    video_bytes = b"0123456789ABCDEFGHIJKLMNOPQRSTUVWXYZ"
    upload_res = client.post(
        reverse("api_local_tasks_upload"),
        {"file": SimpleUploadedFile("clip.mp4", video_bytes, content_type="video/mp4")},
    )
    assert upload_res.status_code == 201
    up_data = upload_res.json()
    media_url = up_data["videoUrl"]
    assert media_url.startswith("/node/api/local-tasks/media/")

    full_stream = client.get(media_url)
    assert full_stream.status_code == 200
    assert full_stream["Accept-Ranges"] == "bytes"
    assert b"".join(full_stream.streaming_content) == video_bytes

    part_stream = client.get(media_url, HTTP_RANGE="bytes=10-19")
    assert part_stream.status_code == 206
    assert part_stream["Content-Range"] == f"bytes 10-19/{len(video_bytes)}"
    assert b"".join(part_stream.streaming_content) == b"ABCDEFGHIJ"

    bad_range = client.get(media_url, HTTP_RANGE="bytes=500-600")
    assert bad_range.status_code == 416

    traversal = client.get(reverse("api_local_tasks_media", args=["bad-token.mp4"]))
    assert traversal.status_code == 404

    # Saved FILE task exposes /video/ endpoint with Range streaming as well.
    created_task = client.post(
        reverse("api_local_tasks"),
        data=json.dumps(
            {
                "name": "回放样片",
                "sourceUrl": up_data["filePath"],
                "config": {"scenarios": [{"scenarioCode": "fire_detect"}]},
            }
        ),
        content_type="application/json",
    )
    assert created_task.status_code == 201
    task_video_url = created_task.json()["item"]["videoUrl"]
    assert task_video_url is not None
    task_part = client.get(task_video_url, HTTP_RANGE="bytes=0-9")
    assert task_part.status_code == 206
    assert b"".join(task_part.streaming_content) == b"0123456789"


@pytest.mark.django_db
def test_batch1_binding_id_uniqueness_low_fps_zero_trackfps_and_window_refresh(
    tmp_path: Path,
) -> None:
    # 1. Duplicate explicit taskScenarioId must fail validation instead of silently overwriting.
    with pytest.raises(ValueError, match="重复"):
        validate_and_normalize_config(
            {
                "scenarios": [
                    {"taskScenarioId": "bind-03", "scenarioCode": "helmet_missing"},
                    {"taskScenarioId": "bind-03", "scenarioCode": "fire_detect"},
                ]
            }
        )

    # 2. Omitted ID after middle deletion avoids colliding with existing bind-03.
    norm = validate_and_normalize_config(
        {
            "sampling": {"mode": "EVERY_N_SECONDS", "value": 3600},
            "scenarios": [
                {"taskScenarioId": "bind-01", "scenarioCode": "helmet_missing", "trackFps": 0},
                {"taskScenarioId": "bind-03", "scenarioCode": "fire_detect"},
                {"scenarioCode": "smoke_detect"},
            ],
        }
    )
    assert [s["taskScenarioId"] for s in norm["scenarios"]] == ["bind-01", "bind-03", "bind-02"]
    assert norm["scenarios"][0]["trackFps"] == 0.0

    spec, _sha = build_runtime_spec(1, "低频与零跟踪", 1, "rtsp://cam/1", norm)
    assert spec["scenarios"][0]["inferFps"] == pytest.approx(round(1.0 / 3600.0, 6))
    assert spec["scenarios"][0]["trackFps"] == 0.0

    # 3. Patrol window "every 10s observe 5s" caps at 128 windows (~21m15s); refresh < 21m, not 6h.
    now = datetime(2026, 12, 7, 4, 0, tzinfo=UTC)
    patrol_cfg = validate_and_normalize_config(
        {
            "schedule": {"mode": "PATROL", "intervalSeconds": 10, "observeSeconds": 5},
            "scenarios": [{"scenarioCode": "helmet_missing"}],
        }
    )
    windows = compute_windows(patrol_cfg, now_utc=now, anchor_utc=now)
    assert len(windows) == 128
    refresh_at = _next_window_refresh_at(windows, now)
    assert timedelta(minutes=5) < (refresh_at - now) < timedelta(minutes=15)


def test_local_task_preserves_helmet_omission_and_explicit_false() -> None:
    config = validate_and_normalize_config(
        {
            "scenarios": [
                {"scenarioCode": "helmet_missing", "trackFps": 0},
                {
                    "scenarioCode": "helmet_missing",
                    "extraParams": {"minHeight": 60, "inferMissingFromPerson": False},
                },
                {"scenarioCode": "vehicle_recognition", "trackFps": 0, "holdSeconds": 0},
            ],
        }
    )

    spec, _sha = build_runtime_spec(1, "场景参数", 1, "rtsp://cam/1", config)
    inherited, overridden, single_frame = spec["scenarios"]
    assert "minHeight" not in inherited["params"]
    assert "inferMissingFromPerson" not in inherited["params"]
    assert inherited["trackFps"] == 0 and inherited["params"]["holdSeconds"] > 0
    assert overridden["params"]["minHeight"] == 60
    assert overridden["params"]["inferMissingFromPerson"] is False
    assert single_frame["trackFps"] == 0 and single_frame["params"]["holdSeconds"] == 0


@pytest.mark.django_db
def test_batch1_stop_failure_preserved_recovery_on_fenced_stopped_and_s3_bucket_sync(
    client, settings, tmp_path: Path, monkeypatch: pytest.MonkeyPatch
) -> None:
    from app.archive.uploader import process_pending_images
    from app.event_records.models import NodeEventImage

    settings.NODE = _settings(tmp_path)
    NodeUser.objects.create_superuser("admin3", password="adminPass123")
    assert client.login(username="admin3", password="adminPass123")

    cfg = settings.NODE
    task = LocalTask.objects.create(
        name="断连保护测试",
        source_type="RTSP",
        source_display="rtsp://cam/protect",
        source_encrypted=encrypt_source(cfg, "rtsp://cam/protect"),
        version=1,
        desired_state="RUNNING",
        config_json=json.dumps(
            validate_and_normalize_config({"scenarios": [{"scenarioCode": "helmet_missing"}]})
        ),
    )
    runs = RunRepository()
    run_id = str(uuid4())
    runs.upsert(
        RunRecord(
            assignment_id=f"local-{task.id}",
            version=1,
            task_id=f"local-{task.id}",
            epoch=1,
            sha256="a" * 64,
            instance="local-inst",
            run_id=run_id,
            actual_state="RUNNING",
            phase="OBSERVING",
            worker_pid=5555,
            lease_until=None,
            last_renewed_at=0.0,
            reason_code=None,
            message=None,
            reported_running=False,
            reported_terminal=False,
            updated_at="2026-12-07T04:00:00Z",
        )
    )

    down_rt = Mock(spec=RuntimeClient)
    down_rt.list_runs.side_effect = RuntimeUnavailable("runtime down")
    monkeypatch.setattr("app.tasks.local.views.RuntimeClient", lambda _s: down_rt)
    monkeypatch.setattr("app.tasks.local.supervisor.RuntimeClient", lambda _s: down_rt)

    # Stop when Runtime unreachable must fail 503 and preserve STOPPING / STOP_PENDING record.
    stop_res = client.post(reverse("api_local_task_stop", args=[task.id]))
    assert stop_res.status_code == 503
    assert stop_res.json()["code"] == "RUNTIME_UNAVAILABLE"
    rec = runs.get(f"local-{task.id}", 1)
    assert rec is not None and rec.actual_state == "STOPPING" and rec.phase == "STOP_PENDING"

    # Once Runtime recovers, reconcile completes stopping and removes RunRecord.
    up_rt = Mock(spec=RuntimeClient)
    up_rt.capabilities.return_value = {"runningTasks": 0, "maxTasks": 2, "availableSlots": 2}
    up_rt.list_runs.return_value = [
        {
            "runId": run_id,
            "assignmentId": f"local-{task.id}",
            "taskVersion": 1,
            "actualState": "RUNNING",
        }
    ]
    reconcile_local_once(cfg, runtime=up_rt, runs=runs)
    up_rt.stop_run.assert_called_once_with(run_id)
    assert runs.get(f"local-{task.id}", 1) is None

    # Recovery: desired_state=RUNNING with stale/fenced STOPPED (phase!=COMPLETED) triggers restart.
    LocalTask.objects.filter(id=task.id).update(desired_state="RUNNING")
    recover_rt = Mock(spec=RuntimeClient)
    recover_rt.capabilities.return_value = {"runningTasks": 0, "maxTasks": 2, "availableSlots": 2}
    recover_rt.list_runs.return_value = [
        {
            "runId": run_id,
            "assignmentId": f"local-{task.id}",
            "taskVersion": 1,
            "actualState": "STOPPED",
            "phase": "STOPPED",
        }
    ]
    recover_rt.start_run.return_value = {
        "runId": str(uuid4()),
        "agentInstanceId": "local-new",
        "actualState": "RUNNING",
        "phase": "STARTING",
        "pid": 6666,
    }
    reconcile_local_once(cfg, runtime=recover_rt, runs=runs)
    recover_rt.start_run.assert_called_once()

    # S3 bucket update on VERIFIED.
    evt = NodeEventRecord.objects.create(
        event_id=str(uuid4()),
        assignment_id=f"local-{task.id}",
        task_version=1,
        run_id=run_id,
        binding_id="bind-01",
        scenario_code="helmet_missing",
        subject_key="track:1",
        observed_at="2026-12-07T04:01:00Z",
        model_digest="c" * 64,
        confidence=0.88,
        frozen_payload="{}",
    )
    img_path = tmp_path / "agent-evidence-staging" / evt.event_id / "img.jpg"
    img_path.parent.mkdir(parents=True)
    img_bytes = b"jpeg-payload-test"
    img_path.write_bytes(img_bytes)
    img_id = str(uuid4())
    NodeEventImage.objects.create(
        image_id=img_id,
        event=evt,
        kind="ANNOTATED_IMAGE",
        bucket="old-bucket",
        object_key="events/test/img.jpg",
        staging_path=str(img_path),
        size_bytes=len(img_bytes),
        sha256=hashlib.sha256(img_bytes).hexdigest(),
        storage_state="STAGED",
    )

    class FakeS3:
        bucket = "new-bucket"

        def put_object(self, key: str, data: bytes, *, content_type: str) -> None:
            assert key == "events/test/img.jpg"

        def get_object(self, key: str) -> bytes:
            return img_bytes

    assert process_pending_images(cfg, client=FakeS3()) == 1  # type: ignore[arg-type]
    refreshed = NodeEventImage.objects.get(image_id=img_id)
    assert refreshed.storage_state == "VERIFIED"
    assert refreshed.bucket == "new-bucket"


@pytest.mark.django_db
def test_package_a_domain_error_middleware_and_runtime_code_mapping(
    client, settings, tmp_path: Path, monkeypatch: pytest.MonkeyPatch
) -> None:
    from app.core.enums import ErrorCode
    from app.tasks.local.spec import SpecValidationError

    settings.NODE = _settings(tmp_path)
    NodeUser.objects.create_superuser("admin_a", password="adminPass123")
    assert client.login(username="admin_a", password="adminPass123")

    # SpecValidationError inherits both ValueError and NodeApiError.
    with pytest.raises(SpecValidationError) as exc_info:
        validate_and_normalize_config({"scenarios": []})
    assert isinstance(exc_info.value, ValueError)
    assert exc_info.value.code == ErrorCode.INVALID_LOCAL_TASK.value

    # Probe bad JSON triggers NodeApiError -> ApiExceptionMiddleware JSON response.
    bad_probe = client.post(
        reverse("api_local_tasks_probe"),
        data="{not-json",
        content_type="application/json",
    )
    assert bad_probe.status_code == 400
    assert bad_probe.json()["code"] == ErrorCode.BAD_REQUEST.value

    # RuntimeRejected carries structured domain code through preview_views.
    fake_rt = Mock(spec=RuntimeClient)
    fake_rt.acquire_preview_lease.side_effect = RuntimeRejected(
        409, "视频文件已分析完成", code="PREVIEW_VIDEO_COMPLETED"
    )
    monkeypatch.setattr("app.tasks.preview_views.RuntimeClient", lambda _s: fake_rt)
    monkeypatch.setattr(
        "app.tasks.preview_views.resolve_local_media_runtime",
        lambda _s: Mock(push_base_url="rtsp://127.0.0.1:8554/algo-preview", ffmpeg_bin="ffmpeg"),
    )
    lease_res = client.post(
        reverse("api_run_preview_lease", args=[uuid4()]),
        data="{}",
        content_type="application/json",
    )
    assert lease_res.status_code == 409
    assert lease_res.json() == {"code": "PREVIEW_VIDEO_COMPLETED", "message": "视频文件已分析完成"}


@pytest.mark.django_db
def test_local_reconcile_reseeds_windows_after_restart_and_isolates_task_failures(
    tmp_path: Path,
) -> None:
    from app.tasks.local import supervisor as local_sup
    from app.tasks.local.crypto import encrypt_source

    cfg = _settings(tmp_path).model_copy(update={"log_timezone": "+00:00"})
    local_sup._WINDOW_REFRESH_AFTER.clear()
    runs = RunRepository()

    schedule_cfg = {
        "scenarios": [{"taskScenarioId": "bind-01", "scenarioCode": "fire_detect"}],
        "schedule": {
            "mode": "INTERVAL",
            "times": ["01:30", "07:30", "13:30", "19:30"],
            # Historical single-frame tasks still start, even with the default two-second hold.
            "observeFrames": 1,
            "timeoutSeconds": 10,
            "shutdowns": [],
        },
    }
    LocalTask.objects.create(
        name="broken-start",
        source_type="RTSP",
        source_display="rtsp://cam1/live",
        source_encrypted=encrypt_source(cfg, "rtsp://cam1/live"),
        version=1,
        desired_state="RUNNING",
        config_json=json.dumps(schedule_cfg, ensure_ascii=False),
    )
    t2 = LocalTask.objects.create(
        name="running-restart-window",
        source_type="RTSP",
        source_display="rtsp://cam2/live",
        source_encrypted=encrypt_source(cfg, "rtsp://cam2/live"),
        version=1,
        desired_state="RUNNING",
        config_json=json.dumps(schedule_cfg, ensure_ascii=False),
    )

    running_id = str(uuid4())
    orphan_id = str(uuid4())
    fake_rt = Mock(spec=RuntimeClient)
    fake_rt.list_pending_events.return_value = []
    fake_rt.capabilities.return_value = {"availableSlots": 4}
    fake_rt.list_runs.return_value = [
        {
            "runId": running_id,
            "agentInstanceId": "prev-inst",
            "assignmentId": f"local-{t2.id}",
            "taskVersion": 1,
            "actualState": "RUNNING",
            "phase": "OBSERVING",
            "pid": 2222,
        },
        {
            "runId": orphan_id,
            "agentInstanceId": "prev-inst",
            "assignmentId": "local-9999",
            "taskVersion": 1,
            "actualState": "RUNNING",
            "phase": "OBSERVING",
            "pid": 3333,
        },
    ]

    # Task t1 fails with RuntimeRejected(400), MUST NOT abort t2 window reseed or orphan stop!
    fake_rt.start_run.side_effect = RuntimeRejected(400, "invalid spec")

    reconcile_local_once(cfg, runtime=fake_rt, runs=runs)
    fake_rt.update_windows.assert_called_once()
    assert fake_rt.update_windows.call_args.args[0] == running_id
    # The two tasks use Shanghai time even if diagnostics are written in UTC.
    start = fake_rt.start_run.call_args.args[0]
    assert start["spec"]["timezone"] == "Asia/Shanghai"
    assert start["spec"]["schedule"]["observeFrames"] == 1
    for windows in (start["windows"], fake_rt.update_windows.call_args.args[1]):
        assert windows
        for window in windows:
            assert datetime.fromisoformat(window["start"]).hour in {5, 11, 17, 23}
    assert running_id in local_sup._WINDOW_REFRESH_AFTER
    fake_rt.stop_run.assert_called_once_with(orphan_id)


def test_harvester_skips_s3_uploads_when_upload_images_false(
    tmp_path: Path, monkeypatch: pytest.MonkeyPatch
) -> None:
    cfg = _settings(tmp_path)
    fake_rt = Mock(spec=RuntimeClient)
    fake_rt.list_pending_events.return_value = []
    called: list[bool] = []
    monkeypatch.setattr(
        "app.event_records.harvester.process_pending_images",
        lambda *_a, **_kw: called.append(True) or 0,
    )
    assert harvest_runtime_events(cfg, fake_rt, upload_images=False) == 0
    assert called == []
