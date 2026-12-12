"""Quota enforcement must preserve in-flight Runtime evidence and its durable state."""

from __future__ import annotations

import os
from concurrent.futures import ThreadPoolExecutor
from pathlib import Path
from unittest.mock import Mock, patch
from uuid import UUID

import pytest
from django.db import DatabaseError
from django.test import RequestFactory, override_settings

from app.archive.uploader import enforce_staging_quota
from app.config.settings import Settings
from app.event_records import handover_images, views
from app.event_records.harvester import harvest_runtime_events
from app.event_records.models import NodeEventImage
from app.event_records.repository import ingest_runtime_delivery
from tests.test_event_pipeline import _delivery


def _ingest(root: Path, delivery: dict[str, object]) -> NodeEventImage:
    record = ingest_runtime_delivery(
        delivery,
        agent_staging_dir=root / "agent-evidence-staging",
        allowed_runtime_staging_dirs=[root / "rt"],
        bucket="node-evidence",
        source_type="LOCAL",
    )
    return NodeEventImage.objects.get(event=record)


def _picture(root: Path, size: int) -> dict[str, object]:
    return _delivery(
        runtime_staging=root / "rt", raw_bytes=None, save_raw=False, ann_bytes=b"x" * size
    )


@pytest.fixture
def quota(tmp_path: Path) -> Settings:
    return Settings(_env_file=None, work_dir=tmp_path, evidence_staging_max_bytes=1024 * 1024)


@pytest.mark.django_db(transaction=True)
def test_quota_during_copy_preserves_new_image_and_evicts_oldest_committed(
    tmp_path: Path, quota: Settings, monkeypatch: pytest.MonkeyPatch
) -> None:
    old = _ingest(tmp_path, _picture(tmp_path, 850_000))
    os.utime(old.staging_path, (1, 1))
    delivery = _picture(tmp_path, 300_000)
    original = next((tmp_path / "rt").rglob("*.jpg"))
    copy = handover_images.atomic_copy_bytes

    with ThreadPoolExecutor(max_workers=1) as executor:

        def cleanup_before_commit(target: Path, data: bytes) -> None:
            copy(target, data)
            assert executor.submit(enforce_staging_quota, quota).result(timeout=5) == 1
            assert target.is_file()

        monkeypatch.setattr(handover_images, "atomic_copy_bytes", cleanup_before_commit)
        new = _ingest(tmp_path, delivery)
    assert not original.exists()
    assert new.storage_state == "STAGED"
    assert Path(new.staging_path).read_bytes() == b"x" * 300_000
    old.refresh_from_db()
    assert old.storage_state == "MISSING"
    assert old.last_error == "AGENT_STAGING_QUOTA_EVICTED"


@pytest.mark.django_db
def test_cleanup_first_retries_busy_event_without_ack_and_continues_page(
    tmp_path: Path, quota: Settings
) -> None:
    runtime = Mock()
    deliveries = [_delivery(runtime_staging=tmp_path / "evidence-staging") for _ in range(2)]
    first, second = deliveries
    runtime.list_pending_events.return_value = deliveries
    directory = (tmp_path / "agent-evidence-staging" / str(first["eventId"])).resolve()
    with handover_images.reserve_for_eviction({directory}):
        assert harvest_runtime_events(quota, runtime, upload_images=False) == 1
        runtime.ack_event.assert_called_once_with(second["eventId"])
        assert not NodeEventImage.objects.filter(event_id=first["eventId"]).exists()
    runtime.list_pending_events.return_value = [first]
    assert harvest_runtime_events(quota, runtime, upload_images=False) == 1
    runtime.ack_event.assert_called_with(first["eventId"])
    images = NodeEventImage.objects.filter(event_id=first["eventId"])
    assert images.count() == 2
    assert all(Path(image.staging_path).is_file() for image in images)


@pytest.mark.django_db
def test_quota_write_failure_preserves_staged_image(tmp_path: Path, quota: Settings) -> None:
    image = _ingest(tmp_path, _picture(tmp_path, 1_100_000))
    with patch("django.db.models.query.QuerySet.update", side_effect=DatabaseError("offline")):
        assert enforce_staging_quota(quota) == 0
    image.refresh_from_db()
    assert image.storage_state == "STAGED"
    assert Path(image.staging_path).is_file()
    assert enforce_staging_quota(quota) == 1


@pytest.mark.django_db
def test_quota_cannot_unlink_preserves_retry_state(tmp_path: Path, quota: Settings) -> None:
    image = _ingest(tmp_path, _picture(tmp_path, 1_100_000))
    NodeEventImage.objects.filter(pk=image.pk).update(storage_state="FAILED", last_error="S3")
    with patch.object(Path, "unlink", side_effect=PermissionError("busy")):
        assert enforce_staging_quota(quota) == 0
    image.refresh_from_db()
    assert image.storage_state == "FAILED"
    assert image.last_error == "S3"
    assert Path(image.staging_path).is_file()


@pytest.mark.django_db
def test_late_manual_retry_cannot_restage_an_evicted_file(tmp_path: Path, quota: Settings) -> None:
    image = _ingest(tmp_path, _picture(tmp_path, 1_100_000))
    request = RequestFactory().post("/node/api/events/images/retry/")
    request.user = Mock(is_authenticated=True, is_active=True, is_staff=True, is_superuser=True)

    def checked_then_evicted(settings: Settings, path: str) -> Path:
        assert enforce_staging_quota(settings) == 1
        return Path(path)

    with (
        override_settings(NODE=quota),
        patch.object(views, "_safe_staging_path", side_effect=checked_then_evicted),
    ):
        views.retry_event_image_api(request, UUID(image.image_id))
    image.refresh_from_db()
    assert image.storage_state == "MISSING"
    assert image.last_error == "AGENT_STAGING_QUOTA_EVICTED"


@pytest.mark.django_db
def test_ingest_rollback_retains_original_for_retry(tmp_path: Path, quota: Settings) -> None:
    delivery = _picture(tmp_path, 1_100_000)
    original = next((tmp_path / "rt").rglob("*.jpg"))
    with patch.object(NodeEventImage.objects, "create", side_effect=DatabaseError("offline")):
        with pytest.raises(DatabaseError):
            _ingest(tmp_path, delivery)
    assert original.is_file()
    assert not list((tmp_path / "agent-evidence-staging").rglob("*.jpg"))
    image = _ingest(tmp_path, delivery)
    assert Path(image.staging_path).is_file()
    assert not original.exists()
    assert enforce_staging_quota(quota) == 1


@pytest.mark.django_db(transaction=True)
def test_interruption_before_commit_allows_orphan_cleanup_and_redelivery(
    tmp_path: Path, quota: Settings
) -> None:
    delivery = _picture(tmp_path, 1_100_000)
    original = next((tmp_path / "rt").rglob("*.jpg"))
    # Simulate exit after the copy, bypassing normal Exception cleanup.
    with patch.object(NodeEventImage.objects, "create", side_effect=SystemExit):
        with pytest.raises(SystemExit):
            _ingest(tmp_path, delivery)
    assert not NodeEventImage.objects.exists()
    assert enforce_staging_quota(quota) == 1
    assert original.is_file()
    recovered = _ingest(tmp_path, delivery)
    assert recovered.storage_state == "STAGED"
    assert Path(recovered.staging_path).read_bytes() == b"x" * 1_100_000
    assert not original.exists()


@pytest.mark.django_db(transaction=True)
def test_interruption_between_eviction_and_unlink_leaves_no_staged_row(
    tmp_path: Path, quota: Settings
) -> None:
    image = _ingest(tmp_path, _picture(tmp_path, 1_100_000))
    leftover = Path(image.staging_path)
    with patch.object(Path, "unlink", side_effect=SystemExit):
        with pytest.raises(SystemExit):
            enforce_staging_quota(quota)
    image.refresh_from_db()
    assert leftover.is_file()
    assert image.storage_state == "MISSING"
    assert image.last_error == "AGENT_STAGING_QUOTA_EVICTED"
    assert enforce_staging_quota(quota) == 1
    assert not leftover.exists()
    assert NodeEventImage.objects.get(pk=image.pk).storage_state == "MISSING"
