"""Copy Runtime evidence into Agent ownership around the event transaction."""

from __future__ import annotations

import hashlib
import os
import re
import threading
from collections.abc import Iterator, Sequence
from contextlib import contextmanager
from datetime import UTC, datetime, timedelta, timezone
from pathlib import Path
from typing import Any
from uuid import uuid4

from app.core.enums import ImageKind, ImageStorageState
from app.storage.seaweedfs import MAX_READ_BYTES

_UUID_RE = re.compile(r"^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$")
_SHA256_RE = re.compile(r"^[0-9a-f]{64}$")
_SHANGHAI_TZ = timezone(timedelta(hours=8))
_FORBIDDEN_SEGMENT_RE = re.compile(r'[/\\:*?"<>|%#\s\x00-\x1f\x7f]+')
_SCENARIO_LABELS: dict[str, str] = {
    "fire_detect": "火焰检测",
    "smoke_detect": "烟雾检测",
    "fire_smoke": "烟火检测",
    "helmet_missing": "未戴安全帽",
}

# A single Agent owns the work directory. Hold the lock only to claim and release
# event directories, never across disk, database or object storage I/O.
_STAGING_LOCK = threading.Lock()
_BUSY_DIRS: set[Path] = set()


@contextmanager
def reserve_for_eviction(directories: set[Path]) -> Iterator[set[Path]]:
    """Skip in-flight handovers and keep their paths out of the eviction snapshot."""
    with _STAGING_LOCK:
        available = directories - _BUSY_DIRS
        _BUSY_DIRS.update(available)
    try:
        yield available
    finally:
        with _STAGING_LOCK:
            _BUSY_DIRS.difference_update(available)


def sanitize_key_segment(raw: str | None, *, max_len: int) -> str:
    """Clean a single S3 object-key path segment so it is safe, readable, and bounded."""
    if not raw:
        return ""
    cleaned = _FORBIDDEN_SEGMENT_RE.sub("_", str(raw).strip())
    cleaned = re.sub(r"_+", "_", cleaned).strip("._")
    if not cleaned or cleaned in {".", ".."}:
        return ""
    if len(cleaned) > max_len:
        cleaned = cleaned[:max_len].strip("._")
    if not cleaned or cleaned in {".", ".."}:
        return ""
    return cleaned


def build_evidence_object_key(
    *,
    kind: str,
    image_id: str,
    observed_at: datetime,
    task_folder: str,
    scenario_label: str,
) -> str:
    """Build key: annotated|raw/{scenario}/{task_folder}/{yyyy-MM-dd}/{HHmmss}_{short}.jpg."""
    prefix = "raw" if kind == ImageKind.RAW_IMAGE else "annotated"
    utc_dt = (
        observed_at.replace(tzinfo=UTC)
        if observed_at.tzinfo is None
        else observed_at.astimezone(UTC)
    )
    local_dt = utc_dt.astimezone(_SHANGHAI_TZ)
    date_folder = local_dt.strftime("%Y-%m-%d")
    time_tag = local_dt.strftime("%H%M%S")
    scene_text = _SCENARIO_LABELS.get(scenario_label, scenario_label)
    safe_scene = sanitize_key_segment(scene_text, max_len=32) or "event"
    safe_task = sanitize_key_segment(task_folder, max_len=64) or "task"
    short_id = image_id.lower()[:8]
    return f"{prefix}/{safe_scene}/{safe_task}/{date_folder}/{time_tag}_{short_id}.jpg"


class EventHandoverError(ValueError):
    pass


class UnsafeEvidencePath(EventHandoverError):
    pass


class EventHandoverConflict(EventHandoverError):
    pass


def atomic_copy_bytes(target: Path, data: bytes) -> None:
    target.parent.mkdir(parents=True, exist_ok=True)
    tmp = target.with_name(f".{target.name}.{uuid4().hex[:8]}.tmp")
    try:
        with tmp.open("xb") as handle:
            handle.write(data)
            handle.flush()
            os.fsync(handle.fileno())
        os.replace(tmp, target)
    finally:
        tmp.unlink(missing_ok=True)


def read_staged_image(
    raw_path: object,
    expected_size: object,
    expected_sha: object,
    allowed_roots: Sequence[Path],
) -> bytes:
    if not isinstance(raw_path, str) or not raw_path:
        raise EventHandoverError("missing staged image path")
    if not isinstance(expected_sha, str) or not _SHA256_RE.fullmatch(expected_sha.lower()):
        raise EventHandoverError("invalid staged image sha256")
    if type(expected_size) is not int or not 0 < expected_size <= MAX_READ_BYTES:
        raise EventHandoverError("invalid staged image size")

    candidate = Path(raw_path)
    if candidate.is_symlink():
        raise UnsafeEvidencePath("symlinks forbidden in evidence handover")
    resolved = candidate.resolve()
    if resolved.is_symlink():
        raise UnsafeEvidencePath("resolved symlink forbidden in evidence handover")
    if not any(resolved.is_relative_to(root.resolve()) for root in allowed_roots):
        raise UnsafeEvidencePath("staged image path escapes allowed staging directory")
    if resolved.suffix.lower() != ".jpg":
        raise EventHandoverError("expected a staged JPEG")
    if not resolved.is_file():
        raise EventHandoverError("staged image file does not exist")

    if resolved.stat().st_size != expected_size:
        raise EventHandoverError("invalid staged image size")
    with resolved.open("rb") as handle:
        data = handle.read(expected_size + 1)
    if len(data) != expected_size:
        raise EventHandoverError("staged image byte size mismatch")
    if data[4:8] == b"ftyp":
        raise EventHandoverError("MP4 cannot be accepted as an event image")
    if hashlib.sha256(data).hexdigest() != expected_sha.lower():
        raise EventHandoverError("staged image sha256 mismatch")
    return data


@contextmanager
def stage_images(
    delivery: dict[str, Any],
    event_id: str,
    *,
    observed_at: datetime,
    task_folder: str,
    scenario_label: str,
    save_raw: bool,
    save_ann: bool,
    agent_staging_dir: Path,
    allowed_runtime_staging_dirs: Sequence[Path],
    bucket: str,
) -> Iterator[list[dict[str, Any]]]:
    capture_pending = delivery.get("capturePending") is True
    raw_images = delivery.get("images")
    image_list = raw_images if isinstance(raw_images, list) else []
    errors_raw = delivery.get("imageErrors")
    image_errors: dict[str, str] = (
        {str(k): str(v) for k, v in errors_raw.items()} if isinstance(errors_raw, dict) else {}
    )

    staged_records: list[dict[str, Any]] = []
    seen_kinds: set[str] = set()
    copied_paths: list[Path] = []
    source_paths_to_cleanup: list[Path] = []
    agent_dir = agent_staging_dir.resolve() / event_id

    with _STAGING_LOCK:
        if agent_dir in _BUSY_DIRS:
            # Transport-level retry. A busy file is not an invalid delivery.
            raise BlockingIOError("event image directory in use")
        _BUSY_DIRS.add(agent_dir)
    try:
        for entry in image_list:
            if not isinstance(entry, dict):
                continue
            kind = str(entry.get("kind") or "")
            if kind not in {ImageKind.RAW_IMAGE, ImageKind.ANNOTATED_IMAGE} or kind in seen_kinds:
                continue
            if kind == ImageKind.RAW_IMAGE and not save_raw:
                continue
            if kind == ImageKind.ANNOTATED_IMAGE and not save_ann:
                continue
            image_id = str(entry.get("imageId") or "").lower()
            if not _UUID_RE.fullmatch(image_id):
                raise EventHandoverError("invalid imageId UUID")
            object_key = build_evidence_object_key(
                kind=kind,
                image_id=image_id,
                observed_at=observed_at,
                task_folder=task_folder,
                scenario_label=scenario_label,
            )
            dest_path = agent_dir / f"{image_id}.jpg"
            if (
                kind == ImageKind.ANNOTATED_IMAGE
                and isinstance(entry.get("sizeBytes"), int)
                and entry["sizeBytes"] > 16 * 1024 * 1024
            ):
                image_errors[kind] = "IMAGE_TOO_LARGE"
                continue
            try:
                data = read_staged_image(
                    entry.get("path"),
                    entry.get("sizeBytes"),
                    entry.get("sha256"),
                    allowed_runtime_staging_dirs,
                )
                if dest_path.resolve() != dest_path:
                    raise UnsafeEvidencePath("image staging path redirected")
                atomic_copy_bytes(dest_path, data)
            except UnsafeEvidencePath:
                raise
            except (EventHandoverError, OSError) as exc:
                image_errors[kind] = "IMAGE_HANDOVER_FAILED"
                if isinstance(exc, OSError):
                    image_errors[kind] = "STAGING_IO_ERROR"
                continue
            copied_paths.append(dest_path)
            source_paths_to_cleanup.append(Path(str(entry["path"])).resolve())
            seen_kinds.add(kind)
            staged_records.append(
                {
                    "image_id": image_id,
                    "kind": kind,
                    "staging_path": str(dest_path)[:512],
                    "bucket": (bucket or "node-evidence")[:128],
                    "object_key": object_key,
                    "size_bytes": len(data),
                    "sha256": str(entry["sha256"]).lower(),
                    "storage_state": ImageStorageState.STAGED.value,
                    "last_error": None,
                }
            )

        for expected_kind, enabled in (
            (ImageKind.RAW_IMAGE.value, save_raw),
            (ImageKind.ANNOTATED_IMAGE.value, save_ann),
        ):
            if enabled and expected_kind not in seen_kinds:
                reserved = delivery.get("reservedImages") or {}
                missing_id = (
                    str(reserved.get(expected_kind) or "") if isinstance(reserved, dict) else ""
                )
                if not _UUID_RE.fullmatch(missing_id):
                    missing_id = str(uuid4())
                if capture_pending and (
                    not isinstance(reserved, dict) or missing_id != reserved.get(expected_kind)
                ):
                    raise EventHandoverError("provisional capture requires a stable imageId")
                object_key = build_evidence_object_key(
                    kind=expected_kind,
                    image_id=missing_id,
                    observed_at=observed_at,
                    task_folder=task_folder,
                    scenario_label=scenario_label,
                )
                err = image_errors.get(expected_kind, "IMAGE_NOT_PRODUCED")[:512]
                staged_records.append(
                    {
                        "image_id": missing_id,
                        "kind": expected_kind,
                        "staging_path": "",
                        "bucket": (bucket or "node-evidence")[:128],
                        "object_key": object_key,
                        "size_bytes": 0,
                        "sha256": "",
                        "storage_state": ImageStorageState.CAPTURING.value
                        if capture_pending
                        else ImageStorageState.MISSING.value,
                        "last_error": None if capture_pending else err,
                    }
                )

        yield staged_records
    except Exception:
        for copied in copied_paths:
            copied.unlink(missing_ok=True)
        raise
    else:
        # Only delete runtime staged copies after MySQL transaction commits cleanly.
        for src in source_paths_to_cleanup:
            src.unlink(missing_ok=True)
    finally:
        with _STAGING_LOCK:
            _BUSY_DIRS.remove(agent_dir)
