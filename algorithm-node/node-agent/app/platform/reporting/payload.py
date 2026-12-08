"""Immutable platform event payload builder selecting only verified ANNOTATED_IMAGE."""

from __future__ import annotations

from datetime import UTC
from typing import Any

from app.event_records.models import NodeEventRecord


def build_platform_event_payload(
    record: NodeEventRecord, *, evidence_ref: str | None
) -> dict[str, Any]:
    dt = (
        record.observed_at.replace(tzinfo=UTC)
        if record.observed_at.tzinfo is None
        else record.observed_at.astimezone(UTC)
    )
    return {
        "eventId": record.event_id,
        "assignmentId": record.assignment_id,
        "taskVersion": int(record.task_version),
        "runId": record.run_id,
        "bindingId": record.binding_id,
        "observedAt": dt.isoformat().replace("+00:00", "Z"),
        "evidenceRef": evidence_ref,
    }
