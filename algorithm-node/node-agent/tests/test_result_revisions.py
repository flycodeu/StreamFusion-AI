"""Exercise negotiated public HTTP calls, persistent routing and independent evidence updates."""

import json
import threading
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path

import pytest

from app.archive.uploader import process_pending_images
from app.config.settings import Settings
from app.event_records.models import NodeEventImage, NodeEventRecord
from app.event_records.repository import EventHandoverError, ingest_runtime_delivery
from app.platform.reporting.sender import process_pending_reports
from app.platform.task_sync.models import Assignment
from app.platform.transport.client import PlatformClient
from tests.test_event_pipeline import _delivery, _InMemoryS3Server


@pytest.mark.django_db
def test_lost_open_ack_late_image_and_restart_keep_the_same_event_and_destination(tmp_path):
    ledger = {}
    received = []

    class Handler(BaseHTTPRequestHandler):
        def log_message(self, *_):
            pass

        def do_POST(self):  # noqa: N802
            body = json.loads(self.rfile.read(int(self.headers["Content-Length"])))
            if self.path == "/internal/algo/v1/nodes/register":
                data = {"resultProtocolVersions": ["2.0"]}
            elif self.path.endswith("/receipts"):
                data = {"leaseExpiresAt": "2026-12-09T00:00:00Z"}
            else:
                assert self.path == "/internal/algo/v2/events/batch"
                received.append((self.headers["X-Agent-Instance"], body))
                acks = []
                for i, item in enumerate(body["items"]):
                    key = item["eventId"], item["revision"]
                    status = "ACCEPTED"
                    if key in ledger:
                        status = "DUPLICATE" if ledger[key] == item else "CONFLICT"
                    ledger.setdefault(key, item)
                    acks.append(dict(index=i, eventId=key[0], revision=key[1], status=status))
                if len(received) == 1:
                    # Drop the socket after committing, before sending any HTTP reply.
                    self.close_connection = True
                    return
                data = {"items": acks}
            raw = json.dumps({"data": data}).encode()
            self.send_response(200)
            self.send_header("Content-Length", str(len(raw)))
            self.end_headers()
            self.wfile.write(raw)

    with _InMemoryS3Server() as s3, ThreadingHTTPServer(("127.0.0.1", 0), Handler) as peer:
        worker = threading.Thread(target=peer.serve_forever, daemon=True)
        worker.start()
        settings = Settings(
            _env_file=None,
            work_dir=tmp_path,
            platform_url=f"http://127.0.0.1:{peer.server_port}",
            node_id="edge",
            platform_token="x" * 32,
            s3_host="127.0.0.1",
            s3_port=s3.port,
            s3_bucket="fixture-results",
        )
        original = PlatformClient(settings)
        restarted = PlatformClient(settings)
        other = PlatformClient(settings.model_copy(update={"node_id": "other"}))
        try:
            original.register()
            delivery = _delivery(runtime_staging=tmp_path / "rt")
            delivery.update(
                modelCode="model1",
                sourceWidth=640,
                sourceHeight=480,
                totalBoxCount=1,
                boxes=[dict(labelCode="hat", confidence=0.91, xyxy=[0.1, 0.1, 0.3, 0.4])],
                resultKind="RECOGNITION",
                output={"schemaVersion": 1, "data": {"mark": "000731", "values": [12, 34]}},
            )
            item = Assignment(
                assignmentId="9001",
                taskId="1001",
                taskVersion=2,
                assignmentEpoch=1,
                desiredState="RUNNING",
                state="ACCEPTED",
                sha256="a" * 64,
            )
            original.pin_result_run(item, delivery["runId"], "2192")
            options = dict(
                agent_staging_dir=tmp_path / "agent-evidence-staging",
                allowed_runtime_staging_dirs=[tmp_path / "rt"],
                bucket="fixture-results",
            )
            delivery["reservedImages"] = {i["kind"]: i["imageId"] for i in delivery["images"]}
            provisional = {**delivery, "capturePending": True, "images": []}
            event = ingest_runtime_delivery(provisional, **options)
            assert (
                NodeEventImage.objects.filter(event=event, storage_state="CAPTURING").count() == 2
            )
            assert process_pending_reports(original) == 0 and not received
            original.report(
                item, "RUNNING", run_id=delivery["runId"], observed_at=delivery["observedAt"]
            )
            original.confirm_result_run(item, delivery["runId"])
            assert process_pending_reports(original) == 0 and len(received) == 1
            first = received[0][1]["items"][0]
            assert first["evidence"]["annotated"]["state"] == "PENDING"
            assert first["resultKind"] == "RECOGNITION"
            assert first["output"] == delivery["output"]
            assert (
                first["taskId"] == "1001"
                and first["cameraId"] == "2192"
                and first["boxes"] == delivery["boxes"]
            )
            NodeEventRecord.objects.filter(pk=event.pk).update(next_retry_at=None)
            other.register()
            assert process_pending_reports(other) == 0 and len(received) == 1
            restarted.register()
            assert process_pending_reports(restarted) == 1
            assert received[0][0] != received[1][0] and received[0][1] == received[1][1]
            assert process_pending_reports(restarted) == 0 and len(received) == 2
            assert process_pending_images(settings) == 0
            assert ingest_runtime_delivery(delivery, **options).pk == event.pk
            assert process_pending_images(settings) == 2
            assert process_pending_reports(restarted) == 1
            second = received[-1][1]["items"][0]
            image = NodeEventImage.objects.get(event=event, kind="ANNOTATED_IMAGE")
            assert first["evidence"]["annotated"]["objectKey"] == image.object_key
            assert image.object_key == (
                f"annotated/未戴安全帽/task_T1001/2026-12-06/200005_{image.pk[:8]}.jpg"
            )
            assert second == dict(
                eventId=first["eventId"],
                revision=2,
                operation="EVIDENCE_UPDATE",
                evidence={
                    "annotated": dict(
                        evidenceId=image.pk,
                        state="READY",
                        sizeBytes=image.size_bytes,
                        sha256=image.sha256,
                        objectKey=image.object_key,
                    )
                },
            )
            assert len(ledger) == 2 and {k[0] for k in ledger} == {event.pk}
            assert process_pending_reports(restarted) == 0
            event.refresh_from_db()
            assert event.platform_state == "ACKED"
        finally:
            original.close()
            restarted.close()
            other.close()
            peer.shutdown()
            worker.join(timeout=2)


@pytest.mark.django_db
def test_invalid_recognition_leaves_staging_and_event_store_untouched(tmp_path: Path) -> None:
    delivery = _delivery(runtime_staging=tmp_path / "rt")
    delivery["resultKind"] = "RECOGNITION"
    delivery["output"] = {"schemaVersion": 1, "data": {"marks": list(range(65))}}
    with pytest.raises(EventHandoverError, match="invalid structured output"):
        ingest_runtime_delivery(
            delivery,
            agent_staging_dir=tmp_path / "agent",
            allowed_runtime_staging_dirs=[tmp_path / "rt"],
            bucket="fixture-results",
        )
    assert not NodeEventRecord.objects.filter(event_id=delivery["eventId"]).exists()
    assert not (tmp_path / "agent").exists()
    assert all(Path(image["path"]).is_file() for image in delivery["images"])


@pytest.mark.django_db
def test_corrupt_staged_picture_preserves_event_with_missing_image(tmp_path):
    delivery = _delivery(runtime_staging=tmp_path / "rt", save_raw=False)
    image = next(i for i in delivery["images"] if i["kind"] == "ANNOTATED_IMAGE")
    Path(image["path"]).write_bytes(b"broken")
    delivery["reservedImages"] = {"ANNOTATED_IMAGE": image["imageId"]}
    event = ingest_runtime_delivery(
        delivery,
        agent_staging_dir=tmp_path / "agent-evidence-staging",
        allowed_runtime_staging_dirs=[tmp_path / "rt"],
        bucket="fixture-results",
    )
    ann = NodeEventImage.objects.get(event=event, kind="ANNOTATED_IMAGE")
    assert event.pk == delivery["eventId"] and ann.pk == image["imageId"]
    assert ann.storage_state == "MISSING" and ann.last_error == "IMAGE_HANDOVER_FAILED"


@pytest.mark.django_db
def test_hundred_events_bound_batches_and_isolate_one_conflict(tmp_path):
    from datetime import UTC, datetime
    from unittest.mock import Mock
    from uuid import uuid4

    from app.event_records.models import ResultRunOrigin
    from app.nodes.sources import source_key

    cfg = Settings(
        _env_file=None,
        work_dir=tmp_path,
        node_id="edge",
        platform_url="http://127.0.0.1:8001",
        platform_token="x" * 32,
    )
    now = datetime.now(UTC)
    origin = source_key(cfg)
    client = Mock(spec=PlatformClient)
    client.settings = cfg
    runs, events = [], []
    for i in range(100):
        run = str(uuid4())
        aid = str(i + 1)
        runs.append(
            ResultRunOrigin(
                run_id=run,
                source_key=origin,
                instance="fixture",
                assignment_id=aid,
                task_version=1,
                task_id=aid,
                camera_id=aid,
                epoch=1,
                protocol=2,
                running_confirmed=True,
            )
        )
        events.append(
            NodeEventRecord(
                event_id=str(uuid4()),
                origin_key=origin,
                result_protocol=2,
                run_id=run,
                assignment_id=aid,
                task_version=1,
                binding_id="b1",
                observed_at=now,
                scenario_code="fire_smoke",
                reason_code="FIRE_DETECTED",
                platform_state="PENDING_SEND",
                result_metadata={
                    "taskId": aid,
                    "cameraId": aid,
                    "assignmentEpoch": 1,
                    "boxes": [],
                    "sourceWidth": 640,
                    "sourceHeight": 480,
                    "totalBoxCount": 0,
                },
            )
        )
    ResultRunOrigin.objects.bulk_create(runs)
    NodeEventRecord.objects.bulk_create(events)
    conflict = events[0].pk
    sizes = []

    def receive(items):
        sizes.append(len(items))
        replies = [
            dict(
                index=i,
                eventId=item["eventId"],
                revision=item["revision"],
                status="CONFLICT" if item["eventId"] == conflict else "ACCEPTED",
            )
            for i, item in enumerate(items)
        ]
        return json.dumps({"data": {"items": list(reversed(replies))}}).encode()

    client.result_batch.side_effect = receive
    assert sum(process_pending_reports(client) for _ in range(4)) == 99
    assert sizes == [32, 32, 32, 4]
    assert NodeEventRecord.objects.filter(platform_state="ACKED").count() == 99
    assert NodeEventRecord.objects.get(pk=conflict).platform_state == "CONFLICT"


def test_slow_evidence_response_does_not_hold_the_open_connection(tmp_path):
    from concurrent.futures import ThreadPoolExecutor

    started, release = threading.Event(), threading.Event()

    class Handler(BaseHTTPRequestHandler):
        def log_message(self, *_):
            pass

        def do_POST(self):  # noqa: N802
            body = json.loads(self.rfile.read(int(self.headers["Content-Length"])))
            if body["items"][0]["revision"] == 2:
                started.set()
                release.wait(5)
            self.send_response(200)
            self.send_header("Content-Length", "2")
            self.end_headers()
            self.wfile.write(b"{}")

    with ThreadingHTTPServer(("127.0.0.1", 0), Handler) as peer:
        server = threading.Thread(target=peer.serve_forever, daemon=True)
        server.start()
        cfg = Settings(
            _env_file=None,
            work_dir=tmp_path,
            node_id="edge",
            platform_token="x" * 32,
            platform_url=f"http://127.0.0.1:{peer.server_port}",
        )
        client = PlatformClient(cfg)
        try:
            with ThreadPoolExecutor(max_workers=2) as pool:
                slow = pool.submit(client.result_batch, [{"revision": 2}])
                assert started.wait(2)
                try:
                    assert (
                        pool.submit(client.result_batch, [{"revision": 1}]).result(timeout=2)
                        == b"{}"
                    )
                    assert not slow.done()
                finally:
                    release.set()
                assert slow.result(timeout=2) == b"{}"
        finally:
            client.close()
            peer.shutdown()
            server.join(timeout=2)


def test_proxy_batch_limit_is_split_and_checked_per_child():
    from unittest.mock import Mock

    from app.platform.reporting.batch import _post_revisions
    from app.platform.transport.client import RejectedRequest

    client = Mock(spec=PlatformClient)
    calls = []

    def receive(items):
        calls.append(len(items))
        if len(items) > 2:
            raise RejectedRequest(413)
        return json.dumps(
            {
                "data": {
                    "items": [
                        {"index": i, **item, "status": "ACCEPTED"} for i, item in enumerate(items)
                    ]
                }
            }
        ).encode()

    client.result_batch.side_effect = receive
    items = [{"eventId": str(i), "revision": 1} for i in range(4)]
    assert [a[0] for a in _post_revisions(client, items)] == ["ACCEPTED"] * 4
    assert calls == [4, 2, 2]
