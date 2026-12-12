"""Exercise video handover and independent reporting over isolated HTTP and S3 peers."""

from __future__ import annotations

import hashlib
import json
import threading
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path
from typing import Any
from unittest.mock import Mock
from uuid import uuid4

import pytest

from app.archive.uploader import enforce_staging_quota, process_pending_images
from app.config.settings import Settings
from app.event_records.harvester import harvest_runtime_events
from app.event_records.models import NodeEventImage, NodeEventRecord, NodeEventVideo
from app.event_records.repository import EventHandoverError, ingest_runtime_delivery
from app.event_records.video import stage_video, video_path
from app.nodes.sources import source_key
from app.platform.reporting.sender import process_pending_reports
from app.platform.reporting.video import process_pending_videos
from app.platform.task_sync.models import Assignment
from app.platform.task_sync.run_actions import refresh_windows
from app.platform.transport.client import PlatformClient, RejectedRequest
from app.tasks.history import TaskHistory
from tests.test_event_pipeline import _delivery, _InMemoryS3Server

MP4 = b"\0\0\0\x18ftypisom" + bytes(1024)


def _alarm(client: PlatformClient, authorized: bool = True) -> dict[str, Any]:
    root = client.settings.work_dir / "evidence-staging"
    delivery = _delivery(runtime_staging=root)
    delivery["videoPending"] = True
    policy = dict(recordingAuthorized=authorized, preRecordSeconds=2, postRecordSeconds=3)
    spec = json.dumps(
        dict(
            schemaVersion="2.2",
            taskId="1001",
            assignmentId="9001",
            taskVersion=2,
            camera={"cameraId": "2192"},
            assignmentEpoch=1,
            sourceOrigin="PLATFORM",
            scenarios=[
                dict(taskScenarioId="bind-01", scenarioCode="helmet_missing", evidence=policy)
            ],
        )
    ).encode()
    digest = hashlib.sha256(spec).hexdigest()
    item = Assignment(
        assignmentId="9001",
        taskId="1001",
        taskVersion=2,
        assignmentEpoch=1,
        desiredState="RUNNING",
        state="ACCEPTED",
        sha256=digest,
    )
    TaskHistory(source_key(client.settings)).record("9001", 2, "1001", digest, spec)
    client.result_protocol = 2
    client.pin_result_run(item, delivery["runId"], "2192")
    client.confirm_result_run(item, delivery["runId"])
    return delivery


def _clip(cfg: Settings, alarm: dict[str, Any], data: bytes = MP4) -> dict[str, Any]:
    eid = str(uuid4())
    path = cfg.work_dir / "evidence-staging" / alarm["runId"] / alarm["eventId"] / f"{eid}.mp4"
    path.parent.mkdir(parents=True, exist_ok=True)
    path.write_bytes(data)
    return dict(
        evidenceId=eid,
        path=str(path),
        state="PARTIAL",
        preMs=2000,
        postMs=123,
        sizeBytes=len(data),
        sha256=hashlib.sha256(data).hexdigest(),
        errorCode="WINDOW_END",
    )


@pytest.mark.django_db
def test_pending_clip_does_not_delay_alarm_or_images_and_replays_after_restart(
    tmp_path: Path,
) -> None:
    videos: list[dict[str, Any]] = []
    authorizations: list[dict[str, Any]] = []
    opens: list[dict[str, Any]] = []
    instances: list[str] = []

    class Peer(BaseHTTPRequestHandler):
        def log_message(self, *_args: object) -> None:
            pass

        def do_POST(self) -> None:  # noqa: N802
            body = json.loads(self.rfile.read(int(self.headers["Content-Length"])))
            assert self.headers["X-Node-Id"] == "edge"
            if self.path == "/internal/algo/v2/events/batch":
                opens.extend(body["items"])
                data = {
                    "items": [
                        dict(
                            index=i,
                            eventId=row["eventId"],
                            revision=row["revision"],
                            status="ACCEPTED",
                        )
                        for i, row in enumerate(body["items"])
                    ]
                }
            elif self.path == "/internal/algo/v2/events/video/authorize":
                authorizations.append(body)
                assert self.headers["X-Agent-Instance"] == client.instance
                assert not any(key.startswith("clips/videos/") for key in s3.objects)
                data = dict(
                    status="AUTHORIZED", eventId=body["eventId"], evidenceId=body["evidenceId"]
                )
            else:
                assert self.path == "/internal/algo/v2/events/video"
                videos.append(body)
                instances.append(self.headers["X-Agent-Instance"])
                if len(videos) == 1:
                    self.close_connection = True
                    return
                data = dict(
                    status="DUPLICATE", eventId=body["eventId"], evidenceId=body["evidenceId"]
                )
            raw = json.dumps({"data": data}).encode()
            self.send_response(200)
            self.send_header("Content-Length", str(len(raw)))
            self.end_headers()
            self.wfile.write(raw)

    with _InMemoryS3Server() as s3, ThreadingHTTPServer(("127.0.0.1", 0), Peer) as peer:
        worker = threading.Thread(target=peer.serve_forever, daemon=True)
        worker.start()
        cfg = Settings(
            _env_file=None,
            work_dir=tmp_path,
            node_id="edge",
            platform_token="a" * 32,
            platform_url=f"http://127.0.0.1:{peer.server_port}",
            s3_host="127.0.0.1",
            s3_port=s3.port,
            s3_bucket="clips",
        )
        client = PlatformClient(cfg)
        restarted = PlatformClient(cfg)
        other = PlatformClient(cfg.model_copy(update={"node_id": "other"}))
        other.result_protocol = restarted.result_protocol = 2
        try:
            alarm = _alarm(client)
            runtime = Mock()
            waiting: dict[str, str] = {}
            runtime.list_pending_events.return_value = [alarm]

            def harvest() -> int:
                return harvest_runtime_events(cfg, runtime, upload_images=False, waiting=waiting)

            assert harvest() == 1
            assert harvest() == 0
            runtime.ack_event.assert_not_called()
            assert process_pending_reports(client, revision=1) == 1
            assert process_pending_images(cfg) == 2
            assert process_pending_reports(client, revision=2) == 1
            assert [it["operation"] for it in opens] == ["OPEN", "EVIDENCE_UPDATE"]
            assert "video" not in json.dumps(opens)
            clip = _clip(cfg, alarm)
            del alarm["videoPending"]
            alarm["video"] = clip
            runtime.ack_event.return_value = False
            assert harvest() == 1
            staged = video_path(cfg, alarm["eventId"], clip["evidenceId"])
            assert staged.read_bytes() == MP4
            assert process_pending_videos(other) == 0
            assert process_pending_videos(client) == 1
            assert not staged.exists()
            assert s3.objects[f"clips/videos/{alarm['eventId']}/{clip['evidenceId']}.mp4"] == MP4
            runtime.ack_event.return_value = True
            waiting.clear()
            assert harvest() == 1
            runtime.ack_event.assert_called_with(alarm["eventId"])
            assert not staged.exists() and NodeEventVideo.objects.count() == 1
            assert process_pending_videos(client) == 0
            NodeEventVideo.objects.update(next_retry_at=None)
            assert process_pending_videos(restarted) == 1
            assert videos[0] == videos[1]
            assert authorizations == [videos[0]]
            assert videos[1] == dict(
                schemaVersion="1.0",
                eventId=alarm["eventId"],
                runId=alarm["runId"],
                bindingId=alarm["bindingId"],
                **{k: v for k, v in clip.items() if k != "path"},
            )
            assert instances == [client.instance, restarted.instance]
            assert NodeEventVideo.objects.get().state == "ACKED"
            assert NodeEventRecord.objects.get().platform_state == "ACKED"
            assert process_pending_videos(restarted) == 0
        finally:
            client.close()
            restarted.close()
            other.close()
            peer.shutdown()
            worker.join(timeout=2)


@pytest.mark.django_db
@pytest.mark.parametrize(
    "case",
    [
        "unauthorized",
        "old_schema",
        "different_camera",
        "path",
        "digest",
        "type",
        "quota",
        "local",
        "missing",
        "coverage",
        "recognition",
        "ready",
    ],
)
def test_video_scope_and_integrity(tmp_path: Path, case: str) -> None:
    from app.tasks.models import TaskHistoryRecord

    cfg = Settings(
        _env_file=None,
        work_dir=tmp_path,
        platform_url="http://127.0.0.1:1",
        node_id="edge",
        platform_token="a" * 32,
        evidence_staging_max_bytes=1024 * 1024,
    )
    client = PlatformClient(cfg)
    try:
        alarm = _alarm(client, case != "unauthorized")
        data = {"quota": MP4 * 1024, "type": b"jpeg"}.get(case, MP4)
        clip = _clip(cfg, alarm, data)
    finally:
        client.close()
    root = tmp_path / "evidence-staging"
    event = ingest_runtime_delivery(
        alarm,
        agent_staging_dir=tmp_path / "agent-evidence-staging",
        allowed_runtime_staging_dirs=[root],
        bucket="clips",
        source_type="LOCAL" if case == "local" else "PLATFORM",
    )
    if case == "recognition":
        event.result_metadata["resultKind"] = "RECOGNITION"
    if case in ("old_schema", "different_camera"):
        spec = json.loads(TaskHistoryRecord.objects.get().spec)
        if case == "old_schema":
            spec["schemaVersion"] = "2.1"
        else:
            spec["camera"]["cameraId"] = "other"
        changed = json.dumps(spec)
        TaskHistoryRecord.objects.update(
            spec=changed, digest=hashlib.sha256(changed.encode()).hexdigest()
        )
    if case == "path":
        clip["path"] = str(tmp_path / "outside.mp4")
    if case == "digest":
        clip["sha256"] = "0" * 64
    if case == "coverage":
        clip["preMs"] = 2001
    if case == "missing":
        clip = dict(
            evidenceId=clip["evidenceId"], state="MISSING", preMs=0, postMs=0, errorCode="NO_FRAMES"
        )
    if case == "ready":
        clip.update(state="READY", postMs=3000)
        del clip["errorCode"]
    if case in (
        "unauthorized",
        "old_schema",
        "different_camera",
        "path",
        "coverage",
        "local",
        "recognition",
    ):
        with pytest.raises(EventHandoverError):
            stage_video(cfg, event, clip, [root])
        assert not NodeEventVideo.objects.exists()
    else:
        stage_video(cfg, event, clip, [root])
        row = NodeEventVideo.objects.get()
        assert row.state == ("PENDING_UPLOAD" if case == "ready" else "PENDING_SEND")
        assert row.missing_reason == {
            "quota": "VIDEO_STAGING_FULL",
            "digest": "VIDEO_HANDOVER_INVALID",
            "type": "VIDEO_HANDOVER_INVALID",
        }.get(case, "")
        with pytest.raises(EventHandoverError):
            stage_video(cfg, event, {**clip, "evidenceId": str(uuid4())}, [root])
    assert NodeEventImage.objects.filter(storage_state="STAGED").count() == 2


@pytest.mark.django_db
@pytest.mark.parametrize("suffix", [".mp4", ".jpg"])
def test_video_cannot_be_handled_as_a_jpeg_or_evicted_by_image_cleanup(
    tmp_path: Path, suffix: str
) -> None:
    cfg = Settings(_env_file=None, work_dir=tmp_path, evidence_staging_max_bytes=1024 * 1024)
    root = tmp_path / "evidence-staging"
    delivery = _delivery(runtime_staging=root, save_raw=False, raw_bytes=None, ann_bytes=MP4)
    image = delivery["images"][0]
    video = Path(image["path"]).with_suffix(suffix)
    if suffix != ".jpg":
        Path(image["path"]).rename(video)
    image["path"] = str(video)
    staging = tmp_path / "agent-evidence-staging"
    ingest_runtime_delivery(
        delivery,
        agent_staging_dir=staging,
        allowed_runtime_staging_dirs=[root],
        bucket="clips",
        source_type="LOCAL",
    )
    assert video.is_file()
    assert NodeEventImage.objects.get().storage_state == "MISSING"
    other = staging / delivery["eventId"] / "clip.mp4"
    other.parent.mkdir(parents=True, exist_ok=True)
    other.write_bytes(MP4 * 1024)
    assert enforce_staging_quota(cfg) == 0 and other.exists()


@pytest.mark.parametrize("status", [401, 403, 404, 409, 503])
def test_revoked_windows_stop_immediately_but_transient_errors_retain_lease(status: int) -> None:
    client = Mock()
    client.fetch_windows.side_effect = RejectedRequest(status)
    rt = Mock()
    with pytest.raises(RejectedRequest):
        refresh_windows(client, rt, Mock(), "run", {})
    if status == 503:
        rt.stop_run.assert_not_called()
    else:
        rt.stop_run.assert_called_once_with("run")
