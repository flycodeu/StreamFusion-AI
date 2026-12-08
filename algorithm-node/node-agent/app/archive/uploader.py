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

        staging_root = (settings.work_dir / "agent-evidence-staging").resolve()
        verified_count = 0
        for image in pending:
            try:
                staging_file = Path(image.staging_path)
                if not staging_file.is_file():
                    raise StorageError("staged file missing from disk")
                data = staging_file.read_bytes()
                if len(data) != int(image.size_bytes):
                    raise StorageError("local staged file size mismatch")
                if hashlib.sha256(data).hexdigest() != image.sha256:
                    raise StorageError("local staged file sha256 mismatch")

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
            except (StorageError, OSError) as exc:
                attempts = int(image.retry_count) + 1
                terminal = attempts >= MAX_IMAGE_RETRIES
                backoff_sec = min(120, 5 * (2 ** max(0, attempts - 1)))
                next_at = (
                    None if terminal else datetime.now(UTC) + timedelta(seconds=backoff_sec)
                )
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
    root = (settings.work_dir / "agent-evidence-staging").resolve()
    if not root.is_dir():
        return 0
    max_bytes = max(1024 * 1024, int(settings.evidence_staging_max_bytes))

    with _UPLOAD_LOCK:
        files: list[tuple[int, int, Path]] = []
        total_bytes = 0
        for candidate in root.rglob("*"):
            if candidate.is_symlink() or not candidate.is_file():
                continue
            try:
                resolved = candidate.resolve()
                if resolved.is_symlink() or not resolved.is_relative_to(root):
                    continue
                stat = resolved.stat()
            except OSError:
                continue
            size = int(stat.st_size)
            total_bytes += size
            files.append((int(stat.st_mtime_ns), size, resolved))

        if total_bytes <= max_bytes or not files:
            return 0

        db_map: dict[str, tuple[str, str]] = {}
        try:
            with db_session():
                rows = list(
                    NodeEventImage.objects.filter(staging_path__gt="").values_list(
                        "image_id", "staging_path", "storage_state"
                    )
                )
        except DatabaseError:
            return 0

        for img_id, raw_path, state in rows:
            try:
                resolved_sp = str(Path(raw_path).resolve())
            except OSError:
                continue
            db_map[resolved_sp] = (str(img_id), str(state))

        prioritized: list[tuple[int, int, int, Path]] = []
        for mtime_ns, size, resolved in files:
            info = db_map.get(str(resolved))
            # Tier 0: unreferenced files, VERIFIED leftovers, or terminal FAILED files.
            # Tier 1: STAGED files (evicted oldest-first only if Tier 0 is insufficient).
            tier = 1 if (info is not None and info[1] == ImageStorageState.STAGED.value) else 0
            prioritized.append((tier, mtime_ns, size, resolved))
        prioritized.sort()

        evicted_count = 0
        evicted_ids: list[str] = []
        for _tier, _mtime, size, resolved in prioritized:
            if total_bytes <= max_bytes:
                break
            try:
                resolved.unlink(missing_ok=True)
                parent = resolved.parent
                if parent.is_dir() and parent.resolve() != root and not any(parent.iterdir()):
                    parent.rmdir()
            except OSError:
                continue
            total_bytes -= size
            evicted_count += 1
            info = db_map.get(str(resolved))
            if info is not None and info[1] in {
                ImageStorageState.STAGED.value,
                ImageStorageState.FAILED.value,
            }:
                evicted_ids.append(info[0])

        if evicted_ids:
            try:
                with db_session():
                    NodeEventImage.objects.filter(
                        image_id__in=evicted_ids,
                        storage_state__in=[
                            ImageStorageState.STAGED.value,
                            ImageStorageState.FAILED.value,
                        ],
                    ).update(
                        storage_state=ImageStorageState.MISSING.value,
                        staging_path="",
                        last_error="AGENT_STAGING_QUOTA_EVICTED",
                    )
            except DatabaseError:
                pass
        return evicted_count
