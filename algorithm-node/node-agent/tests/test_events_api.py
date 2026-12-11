from __future__ import annotations

import hashlib
import json
import logging
import threading
from datetime import UTC, datetime
from http.server import BaseHTTPRequestHandler, HTTPServer
from pathlib import Path
from uuid import uuid4

import pytest
from django.urls import reverse

from app.accounts.models import NodeUser
from app.config.settings import Settings
from app.event_records.models import NodeEventImage, NodeEventRecord
from app.tasks.local.crypto import encrypt_source
from app.tasks.local.models import LocalTask
from app.tasks.local.spec import validate_and_normalize_config


class _S3Server:
    def __init__(self) -> None:
        self.objects: dict[str, bytes] = {}
        objects = self.objects

        class _Handler(BaseHTTPRequestHandler):
            def log_message(self, *_args: object) -> None:
                return

            def do_HEAD(self) -> None:  # noqa: N802
                self.send_response(200)
                self.end_headers()

            def do_PUT(self) -> None:  # noqa: N802
                length = int(self.headers.get("Content-Length") or 0)
                body = self.rfile.read(length) if length > 0 else b""
                key = self.path.strip("/")
                if key:
                    objects[key] = body
                self.send_response(200)
                self.end_headers()

            def do_GET(self) -> None:  # noqa: N802
                key = self.path.strip("/")
                payload = objects.get(key)
                if payload is None:
                    self.send_response(404)
                    self.end_headers()
                    return
                self.send_response(200)
                self.send_header("Content-Length", str(len(payload)))
                self.end_headers()
                self.wfile.write(payload)

        self._server = HTTPServer(("127.0.0.1", 0), _Handler)
        self.port = self._server.server_address[1]
        self._thread = threading.Thread(target=self._server.serve_forever, daemon=True)

    def __enter__(self) -> _S3Server:
        self._thread.start()
        return self

    def __exit__(self, *_args: object) -> None:
        self._server.shutdown()
        self._server.server_close()
        self._thread.join(timeout=2)


def _settings(tmp_path: Path, *, s3_port: int = 0) -> Settings:
    return Settings(
        _env_file=None,
        work_dir=tmp_path,
        platform_url="",
        s3_host="127.0.0.1" if s3_port else "",
        s3_port=s3_port or 8333,
        s3_bucket="node-evidence",
    )


@pytest.mark.django_db
def test_events_list_filtering_and_image_proxy_rbac(
    client, settings, tmp_path: Path, caplog
) -> None:
    events_url = reverse("api_events")
    missing_img_url = reverse("api_event_image", args=[uuid4()])
    assert client.get(events_url).status_code == 401
    assert client.get(missing_img_url).status_code == 401

    cfg = _settings(tmp_path)
    local_task = LocalTask.objects.create(
        name="西门安全帽监测",
        source_type="RTSP",
        source_display="rtsp://192.168.1.50/live",
        source_encrypted=encrypt_source(cfg, "rtsp://192.168.1.50/live"),
        version=1,
        desired_state="RUNNING",
        config_json=json.dumps(
            validate_and_normalize_config({"scenarios": [{"scenarioCode": "helmet_missing"}]})
        ),
    )

    with _S3Server() as s3:
        settings.NODE = _settings(tmp_path, s3_port=s3.port)

        ann_id = str(uuid4())
        raw_id = str(uuid4())
        ann_bytes = b"\xff\xd8\xff\xe0annotated-s3"
        raw_bytes = b"\xff\xd8\xff\xe0raw-staged"

        s3.objects[f"node-evidence/annotated/{ann_id}.jpg"] = ann_bytes
        raw_path = tmp_path / "agent-evidence-staging" / "ev1" / f"{raw_id}.jpg"
        raw_path.parent.mkdir(parents=True, exist_ok=True)
        raw_path.write_bytes(raw_bytes)

        ev_local = NodeEventRecord.objects.create(
            event_id=str(uuid4()),
            source_type="LOCAL",
            assignment_id=f"local-{local_task.id}",
            task_version=1,
            run_id=str(uuid4()),
            binding_id="bind-01",
            scenario_code="helmet_missing",
            observed_at=datetime(2026, 12, 7, 9, 0, 0, tzinfo=UTC),
            confidence=0.92,
            reason_code="HELMET_NOT_WORN",
            save_raw_image=True,
            save_annotated_image=True,
            platform_state="LOCAL_ONLY",
        )
        NodeEventImage.objects.create(
            image_id=ann_id,
            event=ev_local,
            kind="ANNOTATED_IMAGE",
            staging_path="",
            bucket="node-evidence",
            object_key=f"annotated/{ann_id}.jpg",
            size_bytes=len(ann_bytes),
            sha256=hashlib.sha256(ann_bytes).hexdigest(),
            storage_state="VERIFIED",
        )
        NodeEventImage.objects.create(
            image_id=raw_id,
            event=ev_local,
            kind="RAW_IMAGE",
            staging_path=str(raw_path),
            bucket="node-evidence",
            object_key=f"raw/{raw_id}.jpg",
            size_bytes=len(raw_bytes),
            sha256=hashlib.sha256(raw_bytes).hexdigest(),
            storage_state="STAGED",
        )

        outside = tmp_path / "outside.jpg"
        outside.write_bytes(b"secret")
        bad_img_id = str(uuid4())
        ev_plat = NodeEventRecord.objects.create(
            event_id=str(uuid4()),
            source_type="PLATFORM",
            assignment_id="9001",
            task_version=2,
            run_id=str(uuid4()),
            binding_id="bind-02",
            scenario_code="fire_detect",
            observed_at=datetime(2026, 12, 7, 8, 0, 0, tzinfo=UTC),
            confidence=0.88,
            reason_code="FIRE_DETECTED",
            save_raw_image=False,
            save_annotated_image=True,
            platform_state="ACKED",
        )
        NodeEventImage.objects.create(
            image_id=bad_img_id,
            event=ev_plat,
            kind="ANNOTATED_IMAGE",
            staging_path=str(outside),
            bucket="node-evidence",
            object_key=f"annotated/{bad_img_id}.jpg",
            size_bytes=6,
            sha256=hashlib.sha256(b"secret").hexdigest(),
            storage_state="STAGED",
        )

        # Non-superuser: can list, view annotated image from S3, cannot view raw image.
        NodeUser.objects.create_user("viewer", password="viewPass123")
        assert client.login(username="viewer", password="viewPass123")

        all_resp = client.get(events_url)
        assert all_resp.status_code == 200
        body = all_resp.json()
        assert body["total"] == 2
        assert body["canViewRaw"] is False
        assert body["scenarios"] == ["fire_detect", "helmet_missing"]

        # Matching rows with identical timestamps are paged by event ID.
        for _ in range(10):
            ev_plat.pk = str(uuid4())
            ev_plat.save(force_insert=True)
        params = {"source": "PLATFORM", "scenario": "fire_detect", "pageSize": 10}
        first = client.get(events_url, params).json()
        second = client.get(events_url, {**params, "page": 2}).json()
        assert (first["total"], first["pageSize"], first["hasNext"]) == (11, 10, True)
        assert (second["page"], second["hasPrevious"], second["hasNext"]) == (2, True, False)
        ids = [item["eventId"] for item in first["items"] + second["items"]]
        assert len(set(ids)) == 11
        assert ids == sorted(ids, reverse=True)
        assert client.get(events_url, {**params, "page": 50000}).json()["items"] == second["items"]

        local_only = client.get(
            events_url, {"source": "LOCAL", "scenario": "helmet_missing"}
        ).json()
        assert local_only["total"] == 1
        item = local_only["items"][0]
        assert item["taskName"] == "西门安全帽监测"
        assert item["annotatedImage"]["available"] is True
        assert item["annotatedImage"]["url"].endswith(f"/{ann_id}/")
        assert item["rawImage"]["url"] is None

        ann_resp = client.get(reverse("api_event_image", args=[ann_id]))
        assert ann_resp.status_code == 200
        assert ann_resp["Content-Type"] == "image/jpeg"
        assert ann_resp.content == ann_bytes

        assert client.get(reverse("api_event_image", args=[raw_id])).status_code == 403
        # Staging path escaping agent-evidence-staging is blocked.
        assert client.get(reverse("api_event_image", args=[bad_img_id])).status_code == 404
        assert client.get(missing_img_url).status_code == 404

        # Superuser: can view raw image and emits audit log.
        NodeUser.objects.create_superuser("admin", password="adminPass123")
        assert client.login(username="admin", password="adminPass123")
        with caplog.at_level(logging.INFO, logger="streamfusion.audit"):
            raw_resp = client.get(reverse("api_event_image", args=[raw_id]))
        assert raw_resp.status_code == 200
        assert raw_resp.content == raw_bytes
        assert any("action=event_image.view_raw" in rec.getMessage() for rec in caplog.records)


@pytest.mark.django_db
@pytest.mark.parametrize("platform_state", ["LOCAL_ONLY", "PENDING_EVIDENCE", "ACKED"])
def test_event_image_retry_single_and_batch(
    client, settings, tmp_path: Path, platform_state
) -> None:
    NodeUser.objects.create_user("viewer", password="viewPass123")
    NodeUser.objects.create_superuser("admin", password="adminPass123")

    failed_id = str(uuid4())
    missing_id = str(uuid4())
    payload = b"\xff\xd8\xff\xe0retry-jpeg-ok"
    staged_file = tmp_path / "agent-evidence-staging" / "ev-retry" / f"{failed_id}.jpg"
    staged_file.parent.mkdir(parents=True, exist_ok=True)
    staged_file.write_bytes(payload)

    event_id = str(uuid4())
    frozen = json.dumps(
        {
            "eventId": event_id,
            "operation": "EVIDENCE_UPDATE",
            "revision": 2,
            "evidence": {"annotated": {"state": "MISSING", "evidenceId": failed_id}},
        }
    )
    ev = NodeEventRecord.objects.create(
        event_id=event_id,
        source_type="LOCAL" if platform_state == "LOCAL_ONLY" else "PLATFORM",
        result_protocol=2,
        result_revision=2,
        frozen_payload=frozen,
        assignment_id="local-1",
        task_version=1,
        run_id=str(uuid4()),
        binding_id="bind-01",
        scenario_code="fire_detect",
        observed_at=datetime(2026, 12, 7, 10, 0, 0, tzinfo=UTC),
        confidence=0.88,
        reason_code="FIRE_DETECTED",
        save_raw_image=True,
        save_annotated_image=True,
        platform_state=platform_state,
    )
    NodeEventImage.objects.create(
        image_id=failed_id,
        event=ev,
        kind="ANNOTATED_IMAGE",
        staging_path=str(staged_file),
        bucket="node-evidence",
        object_key=f"annotated/{failed_id}.jpg",
        size_bytes=len(payload),
        sha256=hashlib.sha256(payload).hexdigest(),
        storage_state="FAILED",
        retry_count=5,
        last_error="S3 bucket check failed status=403",
    )
    NodeEventImage.objects.create(
        image_id=missing_id,
        event=ev,
        kind="RAW_IMAGE",
        staging_path=str(tmp_path / "agent-evidence-staging" / "ev-retry" / f"{missing_id}.jpg"),
        bucket="node-evidence",
        object_key=f"raw/{missing_id}.jpg",
        size_bytes=12,
        sha256="a" * 64,
        storage_state="FAILED",
        retry_count=5,
        last_error="staged file missing from disk",
    )

    with _S3Server() as s3:
        settings.NODE = _settings(tmp_path, s3_port=s3.port)
        single_url = reverse("api_event_image_retry", args=[failed_id])
        batch_url = reverse("api_event_images_retry_failed")

        assert client.login(username="viewer", password="viewPass123")
        assert client.post(single_url).status_code == 403
        assert client.post(batch_url).status_code == 403

        assert client.login(username="admin", password="adminPass123")
        missing_resp = client.post(reverse("api_event_image_retry", args=[missing_id]))
        assert missing_resp.status_code == 409

        ok_resp = client.post(single_url)
        assert ok_resp.status_code == 200
        body = ok_resp.json()
        assert body["succeeded"] is True
        assert body["image"]["storageState"] == "VERIFIED"
        assert s3.objects[f"node-evidence/annotated/{failed_id}.jpg"] == payload
        assert not staged_file.exists()
        assert client.post(single_url).json()["alreadyVerified"] is True
        ev.refresh_from_db()
        assert (ev.platform_state, ev.result_revision, ev.frozen_payload) == (
            platform_state,
            2,
            frozen,
        )

        # Re-create staged file as FAILED on a second event to verify batch retry endpoint.
        batch_id = str(uuid4())
        batch_file = tmp_path / "agent-evidence-staging" / "ev-retry" / f"{batch_id}.jpg"
        batch_file.parent.mkdir(parents=True, exist_ok=True)
        batch_file.write_bytes(payload)
        ev2 = NodeEventRecord.objects.create(
            event_id=str(uuid4()),
            source_type="LOCAL",
            assignment_id="local-1",
            task_version=1,
            run_id=str(uuid4()),
            binding_id="bind-01",
            scenario_code="fire_detect",
            observed_at=datetime(2026, 12, 7, 10, 5, 0, tzinfo=UTC),
            confidence=0.91,
            reason_code="FIRE_DETECTED",
            save_raw_image=False,
            save_annotated_image=True,
            platform_state="LOCAL_ONLY",
        )
        NodeEventImage.objects.create(
            image_id=batch_id,
            event=ev2,
            kind="ANNOTATED_IMAGE",
            staging_path=str(batch_file),
            bucket="node-evidence",
            object_key=f"annotated/{batch_id}.jpg",
            size_bytes=len(payload),
            sha256=hashlib.sha256(payload).hexdigest(),
            storage_state="FAILED",
            retry_count=5,
            last_error="S3 bucket check failed status=403",
        )
        batch_resp = client.post(batch_url)
        assert batch_resp.status_code == 200
        batch_body = batch_resp.json()
        assert batch_body["attempted"] == 1
        assert batch_body["verified"] == 1
        assert batch_body["failed"] == 0
        assert batch_body["skippedMissing"] == 1


@pytest.mark.django_db
def test_events_api_resolves_platform_task_and_camera_names_and_filters_by_name(
    client, settings, tmp_path: Path
) -> None:
    from app.tasks.models import TaskHistoryRecord

    settings.NODE = _settings(tmp_path)
    NodeUser.objects.create_user("viewer", password="viewPass123")
    assert client.login(username="viewer", password="viewPass123")

    spec = {
        "taskName": "7#棒12m精整冷床翻包机-火焰检测",
        "camera": {
            "deviceName": "7#棒12m精整冷床翻包机",
            "cameraName": "7#棒12m精整冷床翻包机",
        },
        "scenarios": [{"scenarioCode": "fire_detect", "scenarioName": "火焰检测"}],
    }
    TaskHistoryRecord.objects.create(
        source="src-plat",
        assignment_id="2130899005490593793",
        version=1,
        task_id="2130899004970500098",
        epoch=1,
        digest="c" * 64,
        spec=json.dumps(spec, ensure_ascii=False),
        received_at=datetime(2026, 12, 10, 5, 34, 0, tzinfo=UTC),
        state="STOPPED",
        stopped_at=datetime(2026, 12, 10, 5, 35, 0, tzinfo=UTC),
    )
    NodeEventRecord.objects.create(
        event_id=str(uuid4()),
        source_type="PLATFORM",
        origin_key="src-plat",
        assignment_id="2130899005490593793",
        task_version=1,
        run_id=str(uuid4()),
        binding_id="bind-fire",
        scenario_code="fire_detect",
        observed_at=datetime(2026, 12, 10, 5, 35, 10, tzinfo=UTC),
        confidence=0.81,
        reason_code="FIRE_DETECTED",
        save_raw_image=False,
        save_annotated_image=True,
        platform_state="ACKED",
    )

    events_url = reverse("api_events")
    res = client.get(events_url, {"taskId": "冷床翻包机"})
    assert res.status_code == 200
    body = res.json()
    assert body["total"] == 1
    item = body["items"][0]
    assert item["taskName"] == "7#棒12m精整冷床翻包机-火焰检测"
    assert item["deviceName"] == "7#棒12m精整冷床翻包机"
    assert item["cameraName"] == "7#棒12m精整冷床翻包机"

    # Search the event's exact source/version and count all matches before paging.
    from django.utils.timezone import now

    specs, events = [], []
    for index in range(205):
        assignment_id = str(50000 + index)
        specs.append(
            TaskHistoryRecord(
                source="src-plat",
                assignment_id=assignment_id,
                version=1,
                task_id=assignment_id,
                epoch=1,
                digest="a" * 64,
                received_at=now(),
                state="STOPPED",
                spec=json.dumps(
                    {"taskName": f"输送线 {index}", "scenarios": [{"scenarioCode": "hidden_word"}]},
                    ensure_ascii=False,
                ),
            )
        )
        events.append(
            NodeEventRecord(
                event_id=str(uuid4()),
                assignment_id=assignment_id,
                source_type="PLATFORM",
                origin_key="src-plat",
                task_version=1,
                run_id=str(uuid4()),
                binding_id="bind-fire",
                scenario_code="fire_detect",
                observed_at=now(),
                confidence=0.9,
                reason_code="FIRE_DETECTED",
                platform_state="ACKED",
            )
        )
    TaskHistoryRecord.objects.bulk_create(specs)
    NodeEventRecord.objects.bulk_create(events)
    names = client.get(events_url, {"taskId": "输送线", "page": 21, "pageSize": 10}).json()
    assert names["total"] == 205 and len(names["items"]) == 5
    assert client.get(events_url, {"taskId": "hidden_word"}).json()["total"] == 0
