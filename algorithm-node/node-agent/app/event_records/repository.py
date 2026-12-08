"""Atomic runtime->agent delivery verification and durable MySQL handover."""

from __future__ import annotations

import hashlib
import os
import re
from collections.abc import Sequence
from datetime import UTC, datetime
from pathlib import Path
from typing import Any
from uuid import uuid4

from django.db import transaction

from app.core.enums import EventPlatformState, EventSourceType, ImageKind, ImageStorageState
from app.event_records.models import NodeEventImage, NodeEventRecord
from app.tasks.db import db_session

_UUID_RE = re.compile(r"^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$")
_SHA256_RE = re.compile(r"^[0-9a-f]{64}$")


class EventHandoverError(ValueError):
    pass


class EventHandoverConflict(EventHandoverError):
    pass


def _parse_observed_at(raw: object) -> datetime:
    if not isinstance(raw, str) or not raw:
        raise EventHandoverError("missing observedAt")
    try:
        parsed = datetime.fromisoformat(raw.replace("Z", "+00:00"))
    except ValueError as exc:
        raise EventHandoverError("invalid observedAt") from exc
    if parsed.tzinfo is None:
        raise EventHandoverError("observedAt must be timezone-aware")
    return parsed.astimezone(UTC)


def _atomic_copy_bytes(target: Path, data: bytes) -> None:
    target.parent.mkdir(parents=True, exist_ok=True)
    tmp = target.with_name(f".{target.name}.{uuid4().hex[:8]}.tmp")
    with tmp.open("wb") as handle:
        handle.write(data)
        handle.flush()
        os.fsync(handle.fileno())
    os.replace(tmp, target)


def _verify_source_file(
    raw_path: object,
    expected_size: object,
    expected_sha: object,
    allowed_roots: Sequence[Path],
) -> bytes:
    if not isinstance(raw_path, str) or not raw_path:
        raise EventHandoverError("missing staged image path")
    if not isinstance(expected_sha, str) or not _SHA256_RE.fullmatch(expected_sha.lower()):
        raise EventHandoverError("invalid staged image sha256")
    if not isinstance(expected_size, int) or isinstance(expected_size, bool) or expected_size <= 0:
        raise EventHandoverError("invalid staged image size")

    candidate = Path(raw_path)
    if candidate.is_symlink():
        raise EventHandoverError("symlinks forbidden in evidence handover")
    resolved = candidate.resolve()
    if resolved.is_symlink():
        raise EventHandoverError("resolved symlink forbidden in evidence handover")
    if not any(resolved.is_relative_to(root.resolve()) for root in allowed_roots):
        raise EventHandoverError("staged image path escapes allowed staging directory")
    if not resolved.is_file():
        raise EventHandoverError("staged image file does not exist")

    data = resolved.read_bytes()
    if len(data) != expected_size:
        raise EventHandoverError("staged image byte size mismatch")
    if hashlib.sha256(data).hexdigest() != expected_sha.lower():
        raise EventHandoverError("staged image sha256 mismatch")
    return data


def ingest_runtime_delivery(
    delivery: dict[str, Any],
    *,
    agent_staging_dir: Path,
    allowed_runtime_staging_dirs: Sequence[Path],
    bucket: str,
    source_type: str = "PLATFORM",
) -> NodeEventRecord:
    """Validate runtime delivery files, copy into agent staging, and persist atomically."""
    event_id = str(delivery.get("eventId") or "").lower()
    if not _UUID_RE.fullmatch(event_id):
        raise EventHandoverError("invalid eventId UUID")
    assignment_id = str(delivery.get("assignmentId") or "")
    task_version = delivery.get("taskVersion")
    run_id = str(delivery.get("runId") or "")
    binding_id = str(delivery.get("bindingId") or "")
    scenario_code = str(delivery.get("scenarioCode") or "")
    if (
        not assignment_id
        or not isinstance(task_version, int)
        or isinstance(task_version, bool)
        or task_version <= 0
        or not run_id
        or not binding_id
        or not scenario_code
    ):
        raise EventHandoverError("missing required event metadata")
    observed_at = _parse_observed_at(delivery.get("observedAt"))

    with db_session():
        existing = NodeEventRecord.objects.filter(event_id=event_id).first()
        if existing is not None:
            if (
                existing.assignment_id == assignment_id
                and existing.task_version == task_version
                and existing.run_id == run_id
                and existing.binding_id == binding_id
            ):
                return existing
            raise EventHandoverConflict(f"conflicting eventId handover: {event_id}")

    policy = delivery.get("evidencePolicy")
    policy_dict = policy if isinstance(policy, dict) else {}
    save_raw = bool(policy_dict.get("saveRawImage", False))
    save_ann = bool(policy_dict.get("saveAnnotatedImage", False))

    raw_images = delivery.get("images")
    image_list = raw_images if isinstance(raw_images, list) else []
    errors_raw = delivery.get("imageErrors")
    image_errors: dict[str, str] = (
        {str(k): str(v) for k, v in errors_raw.items()}
        if isinstance(errors_raw, dict)
        else {}
    )

    staged_records: list[dict[str, Any]] = []
    seen_kinds: set[str] = set()
    copied_paths: list[Path] = []
    source_paths_to_cleanup: list[Path] = []
    agent_dir = agent_staging_dir.resolve() / event_id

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
            data = _verify_source_file(
                entry.get("path"),
                entry.get("sizeBytes"),
                entry.get("sha256"),
                allowed_runtime_staging_dirs,
            )
            prefix = "raw" if kind == ImageKind.RAW_IMAGE else "annotated"
            dest_path = agent_dir / f"{image_id}.jpg"
            _atomic_copy_bytes(dest_path, data)
            copied_paths.append(dest_path)
            source_paths_to_cleanup.append(Path(str(entry["path"])).resolve())
            seen_kinds.add(kind)
            staged_records.append(
                {
                    "image_id": image_id,
                    "kind": kind,
                    "staging_path": str(dest_path)[:512],
                    "bucket": (bucket or "node-evidence")[:128],
                    "object_key": f"{prefix}/{image_id}.jpg",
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
                prefix = "raw" if expected_kind == ImageKind.RAW_IMAGE else "annotated"
                missing_id = str(uuid4())
                err = image_errors.get(expected_kind, "IMAGE_NOT_PRODUCED")[:512]
                staged_records.append(
                    {
                        "image_id": missing_id,
                        "kind": expected_kind,
                        "staging_path": "",
                        "bucket": (bucket or "node-evidence")[:128],
                        "object_key": f"{prefix}/{missing_id}.jpg",
                        "size_bytes": 0,
                        "sha256": "",
                        "storage_state": ImageStorageState.MISSING.value,
                        "last_error": err,
                    }
                )

        if source_type != EventSourceType.PLATFORM:
            initial_state = EventPlatformState.LOCAL_ONLY.value
        elif save_ann and any(
            r["kind"] == ImageKind.ANNOTATED_IMAGE
            and r["storage_state"] == ImageStorageState.STAGED
            for r in staged_records
        ):
            initial_state = EventPlatformState.PENDING_EVIDENCE.value
        else:
            initial_state = EventPlatformState.PENDING_SEND.value

        with db_session(), transaction.atomic():
            existing_tx = NodeEventRecord.objects.filter(event_id=event_id).first()
            if existing_tx is not None:
                return existing_tx
            record = NodeEventRecord.objects.create(
                event_id=event_id,
                source_type=source_type[:16],
                assignment_id=assignment_id[:64],
                task_version=task_version,
                run_id=run_id[:128],
                binding_id=binding_id[:64],
                scenario_code=scenario_code[:64],
                subject_key=str(delivery.get("subjectKey") or "")[:64],
                observed_at=observed_at,
                model_digest=str(delivery.get("modelSha256") or "")[:64],
                confidence=float(delivery.get("confidence", 0.0) or 0.0),
                reason_code=str(delivery.get("reasonCode") or "")[:64],
                save_raw_image=save_raw,
                save_annotated_image=save_ann,
                platform_state=initial_state,
            )
            for item in staged_records:
                NodeEventImage.objects.create(event=record, **item)
    except Exception:
        for copied in copied_paths:
            copied.unlink(missing_ok=True)
        raise

    # Only delete runtime staged copies after MySQL transaction commits cleanly.
    for src in source_paths_to_cleanup:
        src.unlink(missing_ok=True)
    return record
