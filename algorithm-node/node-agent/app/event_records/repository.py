"""Atomic runtime->agent delivery verification and durable MySQL handover."""

from __future__ import annotations

from collections.abc import Sequence
from datetime import UTC, datetime
from pathlib import Path
from typing import Any

from django.db import transaction

from app.core.enums import EventPlatformState, EventSourceType, ImageKind, ImageStorageState
from app.event_records.handover_images import (
    _UUID_RE,
    EventHandoverConflict,
    EventHandoverError,
    stage_images,
)
from app.event_records.models import NodeEventImage, NodeEventRecord, ResultRunOrigin
from app.tasks.db import db_session
from app.tasks.models import TaskHistoryRecord

__all__ = ["EventHandoverConflict", "EventHandoverError", "ingest_runtime_delivery"]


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

    capture_pending = delivery.get("capturePending") is True
    with db_session():
        existing = NodeEventRecord.objects.filter(event_id=event_id).first()
        if existing is not None:
            if (
                existing.assignment_id != assignment_id
                or existing.task_version != task_version
                or existing.run_id != run_id
                or existing.binding_id != binding_id
                or existing.source_type != source_type
                or existing.scenario_code != scenario_code
                or existing.observed_at != observed_at
            ):
                raise EventHandoverConflict(f"conflicting eventId handover: {event_id}")
            if (
                capture_pending
                or not NodeEventImage.objects.filter(
                    event=existing, storage_state=ImageStorageState.CAPTURING
                ).exists()
            ):
                return existing

    policy = delivery.get("evidencePolicy")
    policy_dict = policy if isinstance(policy, dict) else {}
    save_raw = bool(policy_dict.get("saveRawImage", False))
    save_ann = bool(policy_dict.get("saveAnnotatedImage", False))

    with stage_images(
        delivery,
        event_id,
        save_raw=save_raw,
        save_ann=save_ann,
        agent_staging_dir=agent_staging_dir,
        allowed_runtime_staging_dirs=allowed_runtime_staging_dirs,
        bucket=bucket,
    ) as staged_records:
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
            existing_tx = (
                NodeEventRecord.objects.select_for_update().filter(event_id=event_id).first()
            )
            if existing_tx is not None:
                record = existing_tx
                if not capture_pending:
                    for fields in staged_records:
                        image = NodeEventImage.objects.filter(
                            event=record, kind=fields["kind"]
                        ).first()
                        if image is None or image.image_id != fields["image_id"]:
                            raise EventHandoverConflict(
                                "completed evidence differs from capture intent"
                            )
                        if image.storage_state == ImageStorageState.CAPTURING:
                            NodeEventImage.objects.filter(pk=image.pk).update(
                                **{
                                    k: v
                                    for k, v in fields.items()
                                    if k not in ("image_id", "kind", "bucket")
                                }
                            )
            else:
                origin = (
                    ResultRunOrigin.objects.filter(run_id=run_id).first()
                    if source_type == EventSourceType.PLATFORM
                    else None
                )
                if origin and (
                    origin.assignment_id != assignment_id or origin.task_version != task_version
                ):
                    raise EventHandoverConflict("event assignment differs from the original run")
                origin_key = origin.source_key if origin else ""
                if not origin and source_type == EventSourceType.PLATFORM:
                    # Older workers can finish after an upgrade. Only an unambiguous original
                    # task history may select a v1 destination.
                    keys = list(
                        TaskHistoryRecord.objects.filter(
                            assignment_id=assignment_id, version=task_version
                        )
                        .values_list("source", flat=True)
                        .distinct()[:2]
                    )
                    if len(keys) == 1:
                        origin_key = keys[0]
                protocol = origin.protocol if origin else 1
                details: dict[str, Any] = {}
                if origin and protocol == 2:
                    details = {
                        "taskId": origin.task_id,
                        "cameraId": origin.camera_id,
                        "assignmentEpoch": origin.epoch,
                        "modelCode": delivery.get("modelCode"),
                        "sourceWidth": delivery.get("sourceWidth"),
                        "sourceHeight": delivery.get("sourceHeight"),
                        "boxes": delivery.get("boxes", []),
                        "totalBoxCount": delivery.get("totalBoxCount", 0),
                    }
                    initial_state = EventPlatformState.PENDING_SEND.value
                if source_type == EventSourceType.PLATFORM and not origin_key:
                    initial_state = EventPlatformState.FAILED.value
                record = NodeEventRecord.objects.create(
                    last_error="ORIGINAL_PLATFORM_UNKNOWN"
                    if initial_state == EventPlatformState.FAILED.value
                    else None,
                    origin_key=origin_key,
                    result_protocol=protocol,
                    result_metadata=details,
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
    return record
