"""Terminal states, bounded retries and retention of the separate alarm video outbox."""

import json
from contextlib import closing
from datetime import UTC, datetime, timedelta
from pathlib import Path
from unittest.mock import Mock, patch

import pytest

from app.archive.uploader import process_pending_images
from app.config.settings import Settings
from app.event_records.harvester import harvest_runtime_events
from app.event_records.models import NodeEventImage, NodeEventRecord, NodeEventVideo
from app.event_records.video import video_path
from app.platform.reporting.sender import MAX_REPORT_RETRIES
from app.platform.reporting.video import MAX_VIDEO_UPLOAD_RETRIES, process_pending_videos
from app.platform.transport.client import PlatformClient, RejectedRequest
from tests.test_event_video import _alarm, _clip


@pytest.fixture
def queued_video(tmp_path: Path, db: None) -> NodeEventVideo:
    cfg = _settings(tmp_path)
    with closing(PlatformClient(cfg)) as client:
        alarm = _alarm(client)
        del alarm["videoPending"]
        alarm["video"] = _clip(cfg, alarm)
        runtime = Mock()
        runtime.list_pending_events.return_value = [alarm]
        assert harvest_runtime_events(cfg, runtime, upload_images=False, waiting={}) == 1
        runtime.ack_event.assert_called_once_with(alarm["eventId"])
    return NodeEventVideo.objects.get()


def _settings(tmp_path: Path) -> Settings:
    return Settings(
        _env_file=None,
        work_dir=tmp_path,
        node_id="edge",
        platform_url="http://127.0.0.1:1",
        platform_token="a" * 32,
        s3_host="",
    )


@pytest.mark.parametrize("expired", [True, False])
def test_no_upload_after_expiry_or_refused_open(
    tmp_path: Path, queued_video: NodeEventVideo, expired: bool
) -> None:
    cfg = _settings(tmp_path)
    path = video_path(cfg, queued_video.pk, queued_video.evidence_id)
    with closing(PlatformClient(cfg)) as client:
        client.result_protocol = 2
        assert process_pending_videos(client) == 0
        assert path.is_file()
        if expired:
            NodeEventVideo.objects.update(created_at=datetime.now(UTC) - timedelta(days=4))
        else:
            NodeEventRecord.objects.update(platform_state="CONFLICT")
        assert process_pending_videos(client) == 1
        queued_video.refresh_from_db()
        assert queued_video.state == "FAILED" and queued_video.retry_count == 0
        assert queued_video.last_error == ("VIDEO_REPLAY_EXPIRED" if expired else "OPEN_REJECTED")
        assert not path.exists()
        assert process_pending_videos(client) == 0


def _receipt(clip: NodeEventVideo, status: str, **changes: str) -> bytes:
    data = dict(eventId=clip.event_id, evidenceId=clip.evidence_id, status=status)
    return json.dumps({"data": {**data, **changes}}).encode()


@pytest.mark.parametrize("status", ["DUPLICATE", "REJECTED"])
def test_preflight_terminal_outcomes_retire_staging_without_put_or_report(
    tmp_path: Path, queued_video: NodeEventVideo, status: str
) -> None:
    cfg = _settings(tmp_path)
    path = video_path(cfg, queued_video.pk, queued_video.evidence_id)
    NodeEventRecord.objects.update(platform_state="ACKED", acked_at=datetime.now(UTC))
    with (
        closing(PlatformClient(cfg)) as client,
        patch.object(client, "authorize_video") as authorize,
        patch.object(client, "result_video") as submit,
        patch("app.platform.reporting.video.client_from_settings") as storage,
    ):
        client.result_protocol = 2
        authorize.return_value = _receipt(queued_video, status)
        assert path.exists()
        assert process_pending_videos(client) == int(status == "DUPLICATE")
        assert process_pending_videos(client) == 0
        queued_video.refresh_from_db()
        assert queued_video.state == ("ACKED" if status == "DUPLICATE" else "FAILED")
        assert bool(queued_video.acked_at) == (status == "DUPLICATE")
        assert not path.exists() and not queued_video.missing_reason
        authorize.assert_called_once()
        storage.assert_not_called()
        submit.assert_not_called()


def test_preflight_requires_matching_grant_and_retries_without_upload(
    tmp_path: Path, queued_video: NodeEventVideo
) -> None:
    cfg = _settings(tmp_path)
    path = video_path(cfg, queued_video.pk, queued_video.evidence_id)
    NodeEventRecord.objects.update(platform_state="ACKED", acked_at=datetime.now(UTC))
    with (
        closing(PlatformClient(cfg)) as client,
        patch.object(client, "authorize_video") as authorize,
        patch.object(client, "result_video") as submit,
        patch("app.platform.reporting.video.client_from_settings") as storage,
    ):
        client.result_protocol = 2
        failures = [
            _receipt(queued_video, "ACCEPTED"),
            _receipt(queued_video, "AUTHORIZED", evidenceId="other"),
            TimeoutError(),
            RejectedRequest(503, retry_after=45),
            _receipt(queued_video, "RETRY", code="EVENT_PENDING"),
        ]
        authorize.side_effect = failures * MAX_REPORT_RETRIES
        for attempt in range(1, MAX_REPORT_RETRIES + 1):
            NodeEventVideo.objects.update(next_retry_at=None)
            assert path.exists()
            assert process_pending_videos(client) == 0
            assert process_pending_videos(client) == 0
            queued_video.refresh_from_db()
            assert queued_video.retry_count == attempt
            if attempt < MAX_REPORT_RETRIES:
                assert queued_video.state == "PENDING_UPLOAD"
                assert queued_video.next_retry_at is not None
        assert not path.exists()
        assert queued_video.state == "FAILED" and not queued_video.missing_reason
        assert authorize.call_count == MAX_REPORT_RETRIES
        storage.assert_not_called()
        submit.assert_not_called()


def test_video_upload_retries_fall_back_to_missing_and_validate_receipts(
    tmp_path: Path, queued_video: NodeEventVideo
) -> None:
    cfg = _settings(tmp_path)
    path = video_path(cfg, queued_video.pk, queued_video.evidence_id)
    NodeEventRecord.objects.update(platform_state="ACKED", acked_at=datetime.now(UTC))
    with (
        closing(PlatformClient(cfg)) as client,
        patch.object(client, "authorize_video") as authorize,
        patch.object(client, "result_video") as submit,
    ):
        client.result_protocol = 2
        authorize.return_value = _receipt(queued_video, "AUTHORIZED")
        for _ in range(MAX_VIDEO_UPLOAD_RETRIES):
            assert path.is_file()
            assert process_pending_videos(client) == 0
            if path.exists():
                assert process_pending_videos(client) == 0
            NodeEventVideo.objects.update(next_retry_at=None)
        submit.assert_not_called()
        assert not path.exists()
        queued_video.refresh_from_db()
        assert queued_video.state == "PENDING_SEND" and queued_video.retry_count == 0
        receipt = dict(eventId=queued_video.event_id, evidenceId=queued_video.evidence_id)
        submit.return_value = json.dumps(
            {"data": dict(receipt, status="ACCEPTED", eventId="other")}
        ).encode()
        assert process_pending_videos(client) == 0
        payload = submit.call_args.args[0]
        assert payload == dict(
            receipt,
            schemaVersion="1.0",
            runId=queued_video.event.run_id,
            bindingId=queued_video.event.binding_id,
            state="MISSING",
            errorCode="VIDEO_UPLOAD_FAILED",
            preMs=0,
            postMs=0,
        )
        NodeEventVideo.objects.update(next_retry_at=None)
        submit.return_value = _receipt(queued_video, "AUTHORIZED")
        assert process_pending_videos(client) == 0
        queued_video.refresh_from_db()
        assert queued_video.state == "PENDING_SEND" and queued_video.acked_at is None
        NodeEventVideo.objects.update(next_retry_at=None)
        submit.return_value = json.dumps(
            {"data": dict(receipt, status="REJECTED", code="DENIED")}
        ).encode()
        assert process_pending_videos(client) == 0
        queued_video.refresh_from_db()
        assert queued_video.state == "FAILED" and queued_video.last_error == "DENIED"
        assert queued_video.retry_count == 3
        assert process_pending_videos(client) == 0
        assert submit.call_count == 3
        assert authorize.call_count == MAX_VIDEO_UPLOAD_RETRIES
        assert NodeEventRecord.objects.get().platform_state == "ACKED"


def test_image_uploader_does_not_upload_or_delete_outside_staging(
    tmp_path: Path, queued_video: NodeEventVideo
) -> None:
    image = NodeEventImage.objects.get(event_id=queued_video.pk, kind="RAW_IMAGE")
    outside = tmp_path / "outside.jpg"
    Path(image.staging_path).rename(outside)
    NodeEventImage.objects.filter(pk=image.pk).update(staging_path=str(outside))
    s3 = Mock()
    assert process_pending_images(_settings(tmp_path), client=s3, image_ids=[image.pk]) == 0
    s3.put_object.assert_not_called()
    assert outside.exists()
