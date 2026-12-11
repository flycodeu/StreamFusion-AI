"""Durable platform event reporter with frozen-body idempotent retry."""

from __future__ import annotations

import http.client
import json
import logging
from datetime import UTC, datetime, timedelta

from django.db import DatabaseError
from django.db.models import Q

from app.core.enums import EventPlatformState, EventSourceType, ImageKind, ImageStorageState
from app.event_records.models import NodeEventImage, NodeEventRecord
from app.nodes.sources import source_key
from app.platform.reporting.batch import send_batch
from app.platform.reporting.payload import build_platform_event_payload
from app.platform.transport.client import PlatformClient, RejectedRequest
from app.tasks.db import db_session

LOG = logging.getLogger("streamfusion.reporting")

EVIDENCE_WAIT_BUDGET_SECONDS = 20
MAX_REPORT_RETRIES = 12


def _resolve_frozen_payload(record: NodeEventRecord, now: datetime) -> tuple[bool, str | None, str]:
    """Return (ready_to_send, evidence_ref, serialized_payload)."""
    if record.frozen_payload:
        return True, record.evidence_ref, record.frozen_payload

    evidence_ref: str | None = None
    if record.save_annotated_image:
        ann = NodeEventImage.objects.filter(
            event=record, kind=ImageKind.ANNOTATED_IMAGE.value
        ).first()
        if ann is not None:
            if ann.storage_state == ImageStorageState.VERIFIED:
                evidence_ref = ann.image_id
            elif ann.storage_state == ImageStorageState.STAGED:
                created = (
                    record.created_at.replace(tzinfo=UTC)
                    if record.created_at.tzinfo is None
                    else record.created_at.astimezone(UTC)
                )
                if (now - created).total_seconds() < EVIDENCE_WAIT_BUDGET_SECONDS:
                    return False, None, ""
            # FAILED / MISSING / expired wait budget -> freeze evidenceRef=None (NEVER RAW_IMAGE!)

    payload = build_platform_event_payload(record, evidence_ref=evidence_ref)
    return True, evidence_ref, json.dumps(payload, ensure_ascii=False)


def process_pending_reports(
    client: PlatformClient, *, limit: int = 32, revision: int | None = None
) -> int:
    source = source_key(client.settings)
    recover_evidence = getattr(client, "result_evidence_recovery", False) is True
    if revision == 2:
        count = send_batch(client, source, limit, 2)
        if recover_evidence:
            count += send_batch(client, source, limit, 3)
        return count
    count = send_batch(client, source, limit, 1)
    if revision is None:
        count += send_batch(client, source, limit, 2)
        if recover_evidence:
            count += send_batch(client, source, limit, 3)
    return count + _send_legacy(client, source, limit)


def _send_legacy(client: PlatformClient, source: str, limit: int) -> int:
    now = datetime.now(UTC)
    try:
        with db_session():
            due_records = list(
                NodeEventRecord.objects.filter(
                    source_type=EventSourceType.PLATFORM.value,
                    origin_key=source,
                    result_protocol=1,
                    platform_state__in=[
                        EventPlatformState.PENDING_EVIDENCE.value,
                        EventPlatformState.PENDING_SEND.value,
                    ],
                )
                .filter(Q(next_retry_at__isnull=True) | Q(next_retry_at__lte=now))
                .order_by("created_at")[:limit]
            )
    except DatabaseError:
        return 0

    acked_count = 0
    for record in due_records:
        with db_session():
            ready, resolved_ref, frozen_json = _resolve_frozen_payload(record, now)
            if not ready:
                continue
            if not record.frozen_payload:
                NodeEventRecord.objects.filter(event_id=record.event_id).update(
                    evidence_ref=resolved_ref,
                    frozen_payload=frozen_json,
                    platform_state=EventPlatformState.PENDING_SEND.value,
                )
                record.evidence_ref = resolved_ref
                record.frozen_payload = frozen_json
                record.platform_state = EventPlatformState.PENDING_SEND.value

        try:
            body = json.loads(frozen_json)
            client.request("/events", body)
        except RejectedRequest as exc:
            if exc.status in (400, 409):
                final_state = (
                    EventPlatformState.CONFLICT.value
                    if exc.status == 409
                    else EventPlatformState.FAILED.value
                )
                err_msg = str(exc)[:512]
                LOG.warning(
                    "Platform rejected event permanently eventId=%s status=%d code=%s",
                    record.event_id,
                    exc.status,
                    exc.code or "-",
                )
                with db_session():
                    NodeEventRecord.objects.filter(event_id=record.event_id).update(
                        platform_state=final_state,
                        last_error=err_msg,
                    )
                continue
            if exc.status == 401:
                with db_session():
                    NodeEventRecord.objects.filter(event_id=record.event_id).update(
                        platform_state=EventPlatformState.PENDING_SEND.value,
                        next_retry_at=datetime.now(UTC) + timedelta(seconds=15),
                        last_error=str(exc)[:512],
                    )
                continue
            attempts = int(record.retry_count) + 1
            terminal = attempts >= MAX_REPORT_RETRIES
            delay = min(300, 5 * (2 ** max(0, attempts - 1)))
            next_pstate = (
                EventPlatformState.FAILED.value
                if terminal
                else EventPlatformState.PENDING_SEND.value
            )
            with db_session():
                NodeEventRecord.objects.filter(event_id=record.event_id).update(
                    platform_state=next_pstate,
                    retry_count=attempts,
                    next_retry_at=(
                        None if terminal else datetime.now(UTC) + timedelta(seconds=delay)
                    ),
                    last_error=str(exc)[:512],
                )
        except (OSError, http.client.HTTPException) as exc:
            attempts = int(record.retry_count) + 1
            terminal = attempts >= MAX_REPORT_RETRIES
            delay = min(300, 5 * (2 ** max(0, attempts - 1)))
            next_pstate = (
                EventPlatformState.FAILED.value
                if terminal
                else EventPlatformState.PENDING_SEND.value
            )
            with db_session():
                NodeEventRecord.objects.filter(event_id=record.event_id).update(
                    platform_state=next_pstate,
                    retry_count=attempts,
                    next_retry_at=(
                        None if terminal else datetime.now(UTC) + timedelta(seconds=delay)
                    ),
                    last_error=type(exc).__name__,
                )
        else:
            with db_session():
                NodeEventRecord.objects.filter(event_id=record.event_id).update(
                    platform_state=EventPlatformState.ACKED.value,
                    acked_at=datetime.now(UTC),
                    last_error=None,
                )
            acked_count += 1

    return acked_count
