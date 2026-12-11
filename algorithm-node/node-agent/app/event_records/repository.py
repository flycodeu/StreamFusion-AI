"""Atomic runtime->agent delivery verification and durable MySQL handover."""

from __future__ import annotations

import json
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
    sanitize_key_segment,
    stage_images,
)
from app.event_records.models import NodeEventImage, NodeEventRecord, ResultRunOrigin
from app.tasks.db import db_session
from app.tasks.models import LocalTask, TaskConfig, TaskHistoryRecord

__all__ = ["EventHandoverConflict", "EventHandoverError", "ingest_runtime_delivery"]


def _extract_spec_labels(
    spec_text: str | None,
    binding_id: str,
    scenario_code: str = "",
) -> tuple[str, str]:
    """Return (task_name, scenario_name) extracted safely from a compiled TaskSpec JSON."""
    if not spec_text:
        return "", ""
    try:
        spec = json.loads(spec_text)
    except (TypeError, ValueError):
        return "", ""
    if not isinstance(spec, dict):
        return "", ""
    task_name = str(spec.get("taskName") or "").strip()
    scenario_name = ""
    scenarios = spec.get("scenarios")
    if isinstance(scenarios, list):
        for item in scenarios:
            if isinstance(item, dict) and str(item.get("taskScenarioId") or "") == binding_id:
                scenario_name = str(item.get("scenarioName") or "").strip()
                break
        if not scenario_name and scenario_code:
            for item in scenarios:
                if isinstance(item, dict) and str(item.get("scenarioCode") or "") == scenario_code:
                    scenario_name = str(item.get("scenarioName") or "").strip()
                    break
    return task_name, scenario_name


def _resolve_naming_context(
    *,
    source_type: str,
    assignment_id: str,
    task_version: int,
    run_id: str,
    binding_id: str,
    scenario_code: str,
) -> tuple[str, str]:
    """Resolve (task_folder, scenario_label) for structured SeaweedFS object keys."""
    if source_type == EventSourceType.LOCAL:
        local_id = assignment_id[6:] if assignment_id.startswith("local-") else assignment_id
        task_name = ""
        scenario_name = ""
        if local_id.isdigit():
            row = (
                LocalTask.objects.filter(id=int(local_id))
                .values_list("name", "config_json")
                .first()
            )
            if row is not None:
                spec_task_name, scenario_name = _extract_spec_labels(
                    row[1], binding_id, scenario_code
                )
                task_name = str(row[0] or "").strip() or spec_task_name
        clean_name = sanitize_key_segment(task_name, max_len=48)
        id_suffix = sanitize_key_segment(local_id, max_len=24) or "0"
        task_folder = f"{clean_name}_L{id_suffix}" if clean_name else f"local_L{id_suffix}"
        return task_folder, (scenario_name or scenario_code)

    origin_task_id = (
        ResultRunOrigin.objects.filter(run_id=run_id).values_list("task_id", flat=True).first()
    )
    spec_row = (
        TaskConfig.objects.filter(assignment_id=assignment_id, version=task_version)
        .values_list("task_id", "spec")
        .first()
    )
    if spec_row is None:
        spec_row = (
            TaskHistoryRecord.objects.filter(assignment_id=assignment_id, version=task_version)
            .values_list("task_id", "spec")
            .first()
        )
    spec_task_id = spec_row[0] if spec_row is not None else ""
    spec_text = spec_row[1] if spec_row is not None else None
    task_name, scenario_name = _extract_spec_labels(spec_text, binding_id, scenario_code)
    task_id = str(origin_task_id or spec_task_id or "").strip()
    clean_name = sanitize_key_segment(task_name, max_len=48)
    if task_id:
        id_tag = f"T{sanitize_key_segment(task_id, max_len=24) or '0'}"
    else:
        id_tag = f"A{sanitize_key_segment(assignment_id, max_len=24) or '0'}"
    task_folder = f"{clean_name}_{id_tag}" if clean_name else f"task_{id_tag}"
    return task_folder, (scenario_name or scenario_code)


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

    result_metadata = {
        key: delivery[key] for key in ("resultKind", "output") if delivery.get(key) is not None
    }
    result_kind = result_metadata.get("resultKind", "ALARM")
    output = result_metadata.get("output")
    if result_kind not in ("ALARM", "RECOGNITION") or (
        result_kind == "RECOGNITION" and output is None
    ):
        raise EventHandoverError("invalid result kind")
    if output is not None:
        if (
            not isinstance(output, dict)
            or set(output) != {"schemaVersion", "data"}
            or type(output["schemaVersion"]) is not int
            or not (1 <= output["schemaVersion"] <= 65535)
            or not isinstance(output["data"], dict)
            or not output["data"]
        ):
            raise EventHandoverError("invalid structured output")
        try:
            encoded = json.dumps(output, ensure_ascii=False, separators=(",", ":"), allow_nan=False)
        except (TypeError, ValueError, RecursionError) as exc:
            raise EventHandoverError("invalid structured output") from exc
        if len(encoded.encode("utf-8")) > 8192:
            raise EventHandoverError("structured output exceeds 8192 bytes")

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
                or existing.result_metadata.get("resultKind") != result_metadata.get("resultKind")
                or json.dumps(existing.result_metadata.get("output"), sort_keys=True)
                != json.dumps(output, sort_keys=True)
            ):
                raise EventHandoverConflict(f"conflicting eventId handover: {event_id}")
            if (
                capture_pending
                or not NodeEventImage.objects.filter(
                    event=existing, storage_state=ImageStorageState.CAPTURING
                ).exists()
            ):
                return existing
        task_folder, scenario_label = _resolve_naming_context(
            source_type=source_type,
            assignment_id=assignment_id,
            task_version=task_version,
            run_id=run_id,
            binding_id=binding_id,
            scenario_code=scenario_code,
        )

    policy = delivery.get("evidencePolicy")
    policy_dict = policy if isinstance(policy, dict) else {}
    save_raw = bool(policy_dict.get("saveRawImage", False))
    save_ann = bool(policy_dict.get("saveAnnotatedImage", False))

    with stage_images(
        delivery,
        event_id,
        observed_at=observed_at,
        task_folder=task_folder,
        scenario_label=scenario_label,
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
                                    if k not in ("image_id", "kind", "bucket", "object_key")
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
                details: dict[str, Any] = dict(result_metadata)
                if origin and protocol == 2:
                    details.update(
                        {
                            "taskId": origin.task_id,
                            "cameraId": origin.camera_id,
                            "assignmentEpoch": origin.epoch,
                            "modelCode": delivery.get("modelCode"),
                            "sourceWidth": delivery.get("sourceWidth"),
                            "sourceHeight": delivery.get("sourceHeight"),
                            "boxes": delivery.get("boxes", []),
                            "totalBoxCount": delivery.get("totalBoxCount", 0),
                        }
                    )
                    initial_state = EventPlatformState.PENDING_SEND.value
                if source_type == EventSourceType.PLATFORM and not origin_key:
                    initial_state = EventPlatformState.FAILED.value
                    last_error = "ORIGINAL_PLATFORM_UNKNOWN"
                elif source_type == EventSourceType.PLATFORM and protocol != 2 and result_metadata:
                    initial_state = EventPlatformState.FAILED.value
                    last_error = "RESULT_PROTOCOL_REQUIRED"
                else:
                    last_error = None
                record = NodeEventRecord.objects.create(
                    last_error=last_error,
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
