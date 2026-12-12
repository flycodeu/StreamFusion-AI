from __future__ import annotations

import hashlib
import json
import threading
from datetime import UTC, datetime, timedelta
from http.server import BaseHTTPRequestHandler, HTTPServer
from pathlib import Path
from unittest.mock import Mock
from urllib.parse import unquote
from uuid import uuid4

import pytest

from app.archive.uploader import MAX_IMAGE_RETRIES, process_pending_images
from app.config.settings import Settings
from app.event_records.models import NodeEventImage, NodeEventRecord
from app.event_records.repository import (
    EventHandoverConflict,
    EventHandoverError,
    ingest_runtime_delivery,
)
from app.nodes.sources import source_key
from app.platform.reporting.sender import EVIDENCE_WAIT_BUDGET_SECONDS, process_pending_reports
from app.platform.transport.client import PlatformClient, RejectedRequest
from app.tasks.models import TaskHistoryRecord


def _make_settings(tmp_path: Path, *, s3_port: int = 8333) -> Settings:
    return Settings(
        _env_file=None,
        work_dir=tmp_path,
        platform_url="http://127.0.0.1:8070",
        node_id="edge-01",
        platform_token="x" * 32,
        s3_host="127.0.0.1",
        s3_port=s3_port,
        s3_bucket="node-evidence",
    )


def _stage_file(
    root: Path, run_id: str, event_id: str, image_id: str, data: bytes
) -> dict[str, object]:
    p = root / run_id / event_id / f"{image_id}.jpg"
    p.parent.mkdir(parents=True, exist_ok=True)
    p.write_bytes(data)
    return {
        "imageId": image_id,
        "path": str(p),
        "sizeBytes": len(data),
        "sha256": hashlib.sha256(data).hexdigest(),
    }


def _delivery(
    *,
    runtime_staging: Path,
    event_id: str | None = None,
    raw_bytes: bytes | None = b"raw-jpg-bytes",
    ann_bytes: bytes | None = b"annotated-jpg-bytes",
    save_raw: bool = True,
    save_annotated: bool = True,
) -> dict[str, object]:
    eid = event_id or str(uuid4())
    run_id = str(uuid4())
    images: list[dict[str, object]] = []
    if raw_bytes is not None:
        raw_entry = _stage_file(runtime_staging, run_id, eid, str(uuid4()), raw_bytes)
        raw_entry["kind"] = "RAW_IMAGE"
        images.append(raw_entry)
    if ann_bytes is not None:
        ann_entry = _stage_file(runtime_staging, run_id, eid, str(uuid4()), ann_bytes)
        ann_entry["kind"] = "ANNOTATED_IMAGE"
        images.append(ann_entry)
    return {
        "eventId": eid,
        "assignmentId": "9001",
        "taskVersion": 2,
        "runId": run_id,
        "bindingId": "bind-01",
        "scenarioCode": "helmet_missing",
        "subjectKey": "track:1",
        "observedAt": "2026-12-06T12:00:05Z",
        "modelSha256": "b" * 64,
        "confidence": 0.91,
        "reasonCode": "HELMET_NOT_WORN",
        "evidencePolicy": {
            "saveRawImage": save_raw,
            "saveAnnotatedImage": save_annotated,
            "preRecordSeconds": 0,
            "postRecordSeconds": 0,
        },
        "images": images,
        "imageErrors": {},
    }


@pytest.fixture
def legacy_history(tmp_path):
    TaskHistoryRecord.objects.create(
        source=source_key(_make_settings(tmp_path)),
        assignment_id="9001",
        version=2,
        task_id="1001",
        epoch=1,
        digest="a" * 64,
        spec="{}",
        received_at=datetime.now(UTC),
        state="RUNNING",
    )


class _InMemoryS3Server:
    def __init__(self) -> None:
        self.objects: dict[str, bytes] = {}
        self.buckets: set[str] = set()
        self.fail_gets = False
        objects = self.objects
        buckets = self.buckets
        outer = self

        class _Handler(BaseHTTPRequestHandler):
            def log_message(self, *_args: object) -> None:
                return

            def do_HEAD(self) -> None:  # noqa: N802
                parts = [p for p in self.path.strip("/").split("/") if p]
                if len(parts) == 1 and parts[0] in buckets:
                    self.send_response(200)
                else:
                    self.send_response(404)
                self.end_headers()

            def do_PUT(self) -> None:  # noqa: N802
                length = int(self.headers.get("Content-Length", "0"))
                body = self.rfile.read(length) if length > 0 else b""
                path = unquote(self.path.strip("/"))
                if "/" not in path:
                    buckets.add(path)
                else:
                    objects[path] = body
                self.send_response(200)
                self.end_headers()

            def do_GET(self) -> None:  # noqa: N802
                if outer.fail_gets:
                    self.send_response(500)
                    self.end_headers()
                    return
                path = unquote(self.path.strip("/"))
                if path not in objects:
                    self.send_response(404)
                    self.end_headers()
                    return
                payload = objects[path]
                self.send_response(200)
                self.send_header("Content-Length", str(len(payload)))
                self.end_headers()
                self.wfile.write(payload)

            def do_DELETE(self) -> None:  # noqa: N802
                objects.pop(unquote(self.path.strip("/")), None)
                self.send_response(204)
                self.end_headers()

        self._server = HTTPServer(("127.0.0.1", 0), _Handler)
        self.port = self._server.server_address[1]
        self._thread = threading.Thread(target=self._server.serve_forever, daemon=True)

    def __enter__(self) -> _InMemoryS3Server:
        self._thread.start()
        return self

    def __exit__(self, *_args: object) -> None:
        self._server.shutdown()
        self._server.server_close()
        self._thread.join(timeout=2)


def test_sigv4_signing_and_auth_header_verification(tmp_path: Path) -> None:
    from app.storage.seaweedfs import SeaweedFsClient

    with _InMemoryS3Server() as s3:
        client = SeaweedFsClient(
            host="127.0.0.1",
            port=s3.port,
            bucket="node-evidence",
            access_key="demo-ak",
            secret_key="demo-sk",
        )
        client.put_object("annotated/test.jpg", b"abc", content_type="image/jpeg")
        assert client.get_object("annotated/test.jpg") == b"abc"


@pytest.mark.django_db
def test_dual_image_seaweedfs_verify_and_annotated_only_platform_reporting(
    tmp_path: Path, legacy_history
) -> None:
    rt_staging = tmp_path / "rt-staging"
    agent_staging = tmp_path / "agent-evidence-staging"

    with _InMemoryS3Server() as s3:
        settings = _make_settings(tmp_path, s3_port=s3.port)
        delivery = _delivery(runtime_staging=rt_staging)
        record = ingest_runtime_delivery(
            delivery,
            agent_staging_dir=agent_staging,
            allowed_runtime_staging_dirs=[rt_staging],
            bucket="node-evidence",
            source_type="PLATFORM",
        )
        assert record.platform_state == "PENDING_EVIDENCE"
        images = {img.kind: img for img in NodeEventImage.objects.filter(event=record)}
        assert set(images) == {"RAW_IMAGE", "ANNOTATED_IMAGE"}
        raw_id = images["RAW_IMAGE"].image_id
        ann_id = images["ANNOTATED_IMAGE"].image_id

        # While ANNOTATED_IMAGE is STAGED, reporter waits briefly rather than dropping evidenceRef.
        client = Mock(spec=PlatformClient)
        client.settings = settings
        assert process_pending_reports(client) == 0
        client.request.assert_not_called()

        # Archive uploads both images to S3, verifies read-back SHA-256, and reclaims local files.
        assert process_pending_images(settings) == 2
        expected_raw = f"raw/未戴安全帽/task_T1001/2026-12-06/200005_{raw_id[:8]}.jpg"
        expected_ann = f"annotated/未戴安全帽/task_T1001/2026-12-06/200005_{ann_id[:8]}.jpg"
        assert images["RAW_IMAGE"].object_key == expected_raw
        assert images["ANNOTATED_IMAGE"].object_key == expected_ann
        assert f"node-evidence/{expected_raw}" in s3.objects
        assert f"node-evidence/{expected_ann}" in s3.objects
        for img in NodeEventImage.objects.filter(event=record):
            assert img.storage_state == "VERIFIED"
            assert img.reclaimed_at is not None
            assert not Path(img.staging_path).exists()

        # First platform call drops response -> replay keeps identical eventId & annotated UUID.
        client.request.side_effect = [OSError("network drop"), b"{}"]
        assert process_pending_reports(client) == 0
        NodeEventRecord.objects.filter(event_id=record.event_id).update(next_retry_at=None)
        assert process_pending_reports(client) == 1
        sent_bodies = [call.args[1] for call in client.request.call_args_list]
        assert len(sent_bodies) == 2
        assert sent_bodies[0] == sent_bodies[1]
        assert sent_bodies[0]["evidenceRef"] == ann_id
        assert raw_id not in json.dumps(sent_bodies[0])

        refreshed = NodeEventRecord.objects.get(event_id=record.event_id)
        assert refreshed.platform_state == "ACKED"


@pytest.mark.django_db
def test_failed_annotated_never_uses_raw_uuid_and_local_tasks_never_send_to_platform(
    tmp_path: Path,
    legacy_history,
) -> None:
    rt_staging = tmp_path / "rt-staging"
    agent_staging = tmp_path / "agent-evidence-staging"

    with _InMemoryS3Server() as s3:
        s3.fail_gets = True
        settings = _make_settings(tmp_path, s3_port=s3.port)
        delivery = _delivery(runtime_staging=rt_staging, save_raw=True, save_annotated=True)
        record = ingest_runtime_delivery(
            delivery,
            agent_staging_dir=agent_staging,
            allowed_runtime_staging_dirs=[rt_staging],
            bucket="node-evidence",
            source_type="PLATFORM",
        )
        # Exhaust retries on read-back failure; staged files MUST NOT be silently deleted.
        for _ in range(MAX_IMAGE_RETRIES):
            NodeEventImage.objects.filter(event=record).update(next_retry_at=None)
            process_pending_images(settings)

        ann = NodeEventImage.objects.get(event=record, kind="ANNOTATED_IMAGE")
        raw = NodeEventImage.objects.get(event=record, kind="RAW_IMAGE")
        assert ann.storage_state == "FAILED"
        assert raw.storage_state == "FAILED"
        assert Path(ann.staging_path).exists()

        # Force wait expiration -> platform event sends with evidenceRef=None (NEVER raw UUID).
        past = datetime.now(UTC) - timedelta(seconds=EVIDENCE_WAIT_BUDGET_SECONDS + 5)
        NodeEventRecord.objects.filter(event_id=record.event_id).update(created_at=past)
        client = Mock(spec=PlatformClient)
        client.settings = settings
        assert process_pending_reports(client) == 1
        sent = client.request.call_args.args[1]
        assert sent["evidenceRef"] is None

    # LOCAL source records never queue for platform upload.
    local_delivery = _delivery(runtime_staging=rt_staging, save_raw=False, save_annotated=False)
    local_rec = ingest_runtime_delivery(
        local_delivery,
        agent_staging_dir=agent_staging,
        allowed_runtime_staging_dirs=[rt_staging],
        bucket="node-evidence",
        source_type="LOCAL",
    )
    assert local_rec.platform_state == "LOCAL_ONLY"
    client.request.reset_mock()
    assert process_pending_reports(client) == 0
    client.request.assert_not_called()


@pytest.mark.django_db
def test_handover_rejects_path_escape_and_conflict(tmp_path: Path, legacy_history) -> None:
    rt_staging = tmp_path / "rt-staging"
    agent_staging = tmp_path / "agent-staging"
    outside = tmp_path / "outside.jpg"
    outside.write_bytes(b"secret")
    bad = _delivery(runtime_staging=rt_staging, save_raw=True, save_annotated=False)
    bad["images"] = [
        {
            "imageId": str(uuid4()),
            "kind": "RAW_IMAGE",
            "path": str(outside),
            "sizeBytes": 6,
            "sha256": hashlib.sha256(b"secret").hexdigest(),
        }
    ]
    with pytest.raises(EventHandoverError):
        ingest_runtime_delivery(
            bad,
            agent_staging_dir=agent_staging,
            allowed_runtime_staging_dirs=[rt_staging],
            bucket="node-evidence",
        )

    good = _delivery(runtime_staging=rt_staging, save_raw=False, save_annotated=False)
    ingest_runtime_delivery(
        good,
        agent_staging_dir=agent_staging,
        allowed_runtime_staging_dirs=[rt_staging],
        bucket="node-evidence",
    )
    # Idempotent replay succeeds.
    ingest_runtime_delivery(
        good,
        agent_staging_dir=agent_staging,
        allowed_runtime_staging_dirs=[rt_staging],
        bucket="node-evidence",
    )
    # Conflicting assignment metadata raises conflict.
    with pytest.raises(EventHandoverConflict):
        ingest_runtime_delivery(
            {**good, "assignmentId": "9999"},
            agent_staging_dir=agent_staging,
            allowed_runtime_staging_dirs=[rt_staging],
            bucket="node-evidence",
        )

    # Permanent 409/400 from platform stops retrying cleanly.
    client = Mock(spec=PlatformClient)
    client.settings = _make_settings(tmp_path)
    client.request.side_effect = RejectedRequest(409, "/events", "CONFLICT")
    process_pending_reports(client)
    assert NodeEventRecord.objects.get(event_id=good["eventId"]).platform_state == "CONFLICT"


@pytest.mark.django_db
def test_structured_object_keys_for_platform_and_local_tasks_with_shanghai_rollover(
    tmp_path: Path,
) -> None:
    from app.storage.seaweedfs import SeaweedFsClient
    from app.tasks.local.models import LocalTask
    from app.tasks.models import TaskConfig

    rt_staging = tmp_path / "rt-staging"
    agent_staging = tmp_path / "agent-staging"

    # Platform task with Chinese name + special chars and UTC timestamp rolling into next CST day.
    TaskConfig.objects.create(
        assignment_id="9001",
        version=2,
        task_id="1001",
        instance="inst-1",
        digest="d" * 64,
        spec=json.dumps(
            {
                "taskName": "东区/锅炉房:火焰检测?",
                "scenarios": [{"taskScenarioId": "bind-01", "scenarioName": "明火告警"}],
            },
            ensure_ascii=False,
        ),
    )
    plat_delivery = _delivery(runtime_staging=rt_staging, save_raw=True, save_annotated=True)
    plat_delivery["observedAt"] = "2026-12-09T16:30:05Z"  # 2026-12-10 00:30:05 Asia/Shanghai
    plat_rec = ingest_runtime_delivery(
        plat_delivery,
        agent_staging_dir=agent_staging,
        allowed_runtime_staging_dirs=[rt_staging],
        bucket="node-evidence",
        source_type="PLATFORM",
    )
    plat_imgs = {img.kind: img for img in NodeEventImage.objects.filter(event=plat_rec)}
    ann_id = plat_imgs["ANNOTATED_IMAGE"].image_id
    raw_id = plat_imgs["RAW_IMAGE"].image_id
    assert (
        plat_imgs["ANNOTATED_IMAGE"].object_key
        == f"annotated/明火告警/东区_锅炉房_火焰检测_T1001/2026-12-10/003005_{ann_id[:8]}.jpg"
    )
    assert (
        plat_imgs["RAW_IMAGE"].object_key
        == f"raw/明火告警/东区_锅炉房_火焰检测_T1001/2026-12-10/003005_{raw_id[:8]}.jpg"
    )

    # Local task resolves LocalTask.name and uses _L{id} suffix.
    local_task = LocalTask.objects.create(
        name="仓库入口监控",
        source_type="RTSP",
        source_display="rtsp://127.0.0.1/live",
        source_encrypted="enc",
        config_json=json.dumps(
            {
                "scenarios": [{"taskScenarioId": "bind-01", "scenarioName": "安全帽检测"}],
            },
            ensure_ascii=False,
        ),
    )
    local_delivery = _delivery(runtime_staging=rt_staging, save_raw=False, save_annotated=True)
    local_delivery["assignmentId"] = f"local-{local_task.id}"
    local_delivery["observedAt"] = "2026-12-10T02:05:09Z"  # 2026-12-10 10:05:09 Asia/Shanghai
    local_rec = ingest_runtime_delivery(
        local_delivery,
        agent_staging_dir=agent_staging,
        allowed_runtime_staging_dirs=[rt_staging],
        bucket="node-evidence",
        source_type="LOCAL",
    )
    local_ann = NodeEventImage.objects.get(event=local_rec, kind="ANNOTATED_IMAGE")
    expected_local = (
        f"annotated/安全帽检测/仓库入口监控_L{local_task.id}/2026-12-10/"
        f"100509_{local_ann.image_id[:8]}.jpg"
    )
    assert local_ann.object_key == expected_local

    # Verify SigV4 UTF-8 PUT/GET roundtrip against in-memory S3 server.
    with _InMemoryS3Server() as s3:
        s3_client = SeaweedFsClient(
            host="127.0.0.1",
            port=s3.port,
            bucket="node-evidence",
            access_key="demo-ak",
            secret_key="demo-sk",
        )
        s3_client.put_object(local_ann.object_key, b"\xff\xd8\xffdemo", content_type="image/jpeg")
        assert s3_client.get_object(local_ann.object_key) == b"\xff\xd8\xffdemo"
