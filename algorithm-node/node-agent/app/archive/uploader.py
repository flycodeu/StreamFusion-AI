"""Dual-image SeaweedFS upload, read-back digest verification, and post-verify staging cleanup."""

from __future__ import annotations

import hashlib
import logging
import threading
from datetime import UTC, datetime, timedelta
from pathlib import Path

from django.db import DatabaseError
from django.db.models import Q

from app.config.settings import Settings
from app.core.enums import ImageStorageState
from app.event_records.handover_images import (
    EventHandoverError,
    read_staged_image,
    reserve_for_eviction,
)
from app.event_records.models import NodeEventImage
from app.storage.seaweedfs import SeaweedFsClient, StorageError
from app.tasks.db import db_session

LOG = logging.getLogger("streamfusion.archive")

MAX_IMAGE_RETRIES = 5
_UPLOAD_LOCK = threading.Lock()


def client_from_settings(settings: Settings) -> SeaweedFsClient | None:
    if not settings.s3_host:
        return None
    bucket = settings.s3_bucket.strip() or "node-evidence"
    access = settings.s3_access_key.get_secret_value() if settings.s3_access_key else None
    secret = settings.s3_secret_key.get_secret_value() if settings.s3_secret_key else None
    return SeaweedFsClient(
        host=settings.s3_host,
        port=settings.s3_port,
        bucket=bucket,
        access_key=access,
        secret_key=secret,
    )


def _cleanup_staged_file(path_str: str, *, stop_root: Path | None = None) -> None:
    if not path_str:
        return
    path = Path(path_str)
    try:
        path.unlink(missing_ok=True)
        parent = path.parent
        stop = stop_root.resolve() if stop_root is not None else None
        if (
            parent.is_dir()
            and (stop is None or parent.resolve() != stop)
            and not any(parent.iterdir())
        ):
            parent.rmdir()
    except OSError:
        pass


def process_pending_images(
    settings: Settings,
    *,
    client: SeaweedFsClient | None = None,
    limit: int = 20,
    image_ids: list[str] | None = None,
) -> int:
    """Upload STAGED event images to SeaweedFS, verify byte size+SHA256, then remove staging."""
    s3 = client if client is not None else client_from_settings(settings)
    if s3 is None:
        return 0

    if image_ids is None:
        if not _UPLOAD_LOCK.acquire(blocking=False):
            return 0
    else:
        _UPLOAD_LOCK.acquire()

    try:
        now = datetime.now(UTC)
        try:
            with db_session():
                qs = NodeEventImage.objects.filter(
                    storage_state=ImageStorageState.STAGED.value
                ).filter(Q(next_retry_at__isnull=True) | Q(next_retry_at__lte=now))
                if image_ids is not None:
                    if not image_ids:
                        return 0
                    qs = qs.filter(image_id__in=image_ids)
                pending = list(qs.order_by("created_at")[:limit])
        except DatabaseError:
            return 0

        staging_root = settings.work_dir.resolve() / "agent-evidence-staging"
        verified_count = 0
        for image in pending:
            try:
                staging_file = Path(image.staging_path)
                if (
                    staging_file.parent.parent != staging_root
                    or staging_file.resolve() != staging_file
                    or not image.object_key.endswith(".jpg")
                ):
                    raise StorageError("unexpected staged image location")
                data = read_staged_image(
                    image.staging_path, image.size_bytes, image.sha256, [staging_root]
                )

                s3.put_object(image.object_key, data, content_type="image/jpeg")
                fetched = s3.get_object(image.object_key)
                fetched_sha = hashlib.sha256(fetched).hexdigest()
                if len(fetched) != int(image.size_bytes) or fetched_sha != image.sha256:
                    raise StorageError("S3 read-back SHA-256 verification failed")

                verified_now = datetime.now(UTC)
                with db_session():
                    updated = NodeEventImage.objects.filter(
                        image_id=image.image_id,
                        storage_state=ImageStorageState.STAGED.value,
                    ).update(
                        bucket=s3.bucket,
                        storage_state=ImageStorageState.VERIFIED.value,
                        verified_at=verified_now,
                        last_error=None,
                    )
                if updated:
                    _cleanup_staged_file(image.staging_path, stop_root=staging_root)
                    with db_session():
                        NodeEventImage.objects.filter(
                            image_id=image.image_id,
                            storage_state=ImageStorageState.VERIFIED.value,
                        ).update(reclaimed_at=datetime.now(UTC))
                    verified_count += 1
            except (StorageError, EventHandoverError, OSError) as exc:
                attempts = int(image.retry_count) + 1
                terminal = attempts >= MAX_IMAGE_RETRIES
                backoff_sec = min(120, 5 * (2 ** max(0, attempts - 1)))
                next_at = None if terminal else datetime.now(UTC) + timedelta(seconds=backoff_sec)
                next_state = (
                    ImageStorageState.FAILED.value if terminal else ImageStorageState.STAGED.value
                )
                err_msg = str(exc)[:512]
                LOG.warning(
                    "Evidence archive error imageId=%s kind=%s state=%s attempt=%d error=%s",
                    image.image_id,
                    image.kind,
                    next_state,
                    attempts,
                    err_msg,
                )
                with db_session():
                    NodeEventImage.objects.filter(
                        image_id=image.image_id,
                        storage_state=ImageStorageState.STAGED.value,
                    ).update(
                        storage_state=next_state,
                        retry_count=attempts,
                        next_retry_at=next_at,
                        last_error=err_msg,
                    )
        return verified_count
    finally:
        _UPLOAD_LOCK.release()


def enforce_staging_quota(settings: Settings) -> int:
    """Enforce agent-evidence-staging disk cap by evicting oldest files safely."""
    root = settings.work_dir.resolve() / "agent-evidence-staging"
    if root.resolve() != root or not root.is_dir():
        return 0
    max_bytes = max(1024 * 1024, int(settings.evidence_staging_max_bytes))

    with _UPLOAD_LOCK:
        files: list[tuple[int, int, Path]] = []
        total_bytes = 0
        for candidate in root.glob("*/*"):
            if candidate.suffix != ".jpg" and not (
                candidate.name.startswith(".")
                and ".jpg." in candidate.name
                and candidate.suffix == ".tmp"
            ):
                continue
            if candidate.is_symlink() or not candidate.is_file():
                continue
            try:
                resolved = candidate.resolve()
                if resolved != candidate:
                    continue
                stat = resolved.stat()
            except OSError:
                continue
            size = int(stat.st_size)
            total_bytes += size
            files.append((int(stat.st_mtime_ns), size, resolved))

        if total_bytes <= max_bytes or not files:
            return 0

        with reserve_for_eviction({path.parent for _, _, path in files}) as available:
            candidates = [entry for entry in files if entry[2].parent in available]
            return _evict_files(root, candidates, total_bytes - max_bytes)


def _evict_files(root: Path, files: list[tuple[int, int, Path]], excess: int) -> int:
    evicted_count = 0
    try:
        with db_session():
            rows = NodeEventImage.objects.filter(
                storage_state__in=[ImageStorageState.STAGED, ImageStorageState.FAILED],
                staging_path__gt="",
            ).only("image_id", "staging_path", "storage_state", "last_error")
            owners = {Path(image.staging_path): image for image in rows}

            # Orphans, VERIFIED leftovers and FAILED files precede the oldest STAGED images.
            def priority(item: tuple[int, int, Path]) -> tuple[bool, int]:
                mtime, _, path = item
                owner = owners.get(path)
                return owner is not None and owner.storage_state == ImageStorageState.STAGED, mtime

            files.sort(key=priority)
            for _, size, path in files:
                if excess <= 0:
                    break
                owner = owners.get(path)
                if not _evict_file(path, owner):
                    continue
                excess -= size
                evicted_count += 1
                if path.parent != root:
                    try:
                        path.parent.rmdir()
                    except OSError:
                        pass
    except DatabaseError:
        LOG.warning("Evidence quota cleanup deferred after database error")
    return evicted_count


def _evict_file(path: Path, owner: NodeEventImage | None) -> bool:
    # Commit first so a DB failure cannot leave a retryable record without a file.
    error = "AGENT_STAGING_QUOTA_EVICTED"
    if owner is not None:
        changed = NodeEventImage.objects.filter(
            pk=owner.pk, staging_path=owner.staging_path, storage_state=owner.storage_state
        ).update(storage_state=ImageStorageState.MISSING, staging_path="", last_error=error)
        if not changed:
            return False
    try:
        path.unlink(missing_ok=True)
    except OSError:
        if owner is not None:
            NodeEventImage.objects.filter(
                pk=owner.pk, storage_state=ImageStorageState.MISSING, last_error=error
            ).update(
                storage_state=owner.storage_state,
                staging_path=owner.staging_path,
                last_error=owner.last_error,
            )
        return False
    return True
