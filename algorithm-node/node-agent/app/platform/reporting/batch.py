"""Persist immutable result revisions and acknowledge only their matching batch receipts."""

from __future__ import annotations

import http.client
import json
import random
from datetime import UTC, datetime, timedelta
from typing import Any

from django.db import transaction
from django.db.models import Exists, F, OuterRef, Q, Window
from django.db.models.fields.json import KT
from django.db.models.functions import RowNumber

from app.core.enums import EventPlatformState, ImageKind, ImageStorageState
from app.event_records.models import NodeEventImage, NodeEventRecord, ResultRunOrigin
from app.platform.reporting.payload import build_platform_event_payload
from app.platform.transport.client import PlatformClient, RejectedRequest
from app.tasks.db import db_session

MAX_BATCH = 32
MAX_BYTES = 128 * 1024
HORIZON = timedelta(hours=72)
EVIDENCE_WAIT = timedelta(minutes=5)


def _freeze(record: NodeEventRecord, ann: NodeEventImage | None) -> dict[str, Any] | None:
    if record.frozen_payload:
        return dict(json.loads(record.frozen_payload))
    ref = ann.image_id if ann else None
    body: dict[str, Any]
    annotated: dict[str, Any]
    if record.result_revision == 1:
        body = build_platform_event_payload(record, evidence_ref=None)
        body.pop("evidenceRef")
        body.update({k: v for k, v in record.result_metadata.items() if v is not None})
        body.update(
            operation="OPEN",
            revision=1,
            timeSource="NODE_OBSERVED",
            scenarioCode=record.scenario_code,
            reasonCode=record.reason_code,
            subjectKey=record.subject_key,
            confidence=record.confidence,
        )
        if record.model_digest:
            body["modelSha256"] = record.model_digest
        if ref:
            annotated = {"evidenceId": ref, "state": "PENDING"}
            if ann and ann.object_key:
                annotated["objectKey"] = ann.object_key
        else:
            annotated = {"state": "DISABLED"}
    else:
        if not ann:
            return None
        waiting = ann.storage_state in (ImageStorageState.CAPTURING, ImageStorageState.STAGED)
        if waiting and (record.acked_at or record.created_at) > datetime.now(UTC) - EVIDENCE_WAIT:
            return None
        body = {
            "operation": "EVIDENCE_UPDATE",
            "eventId": record.event_id,
            "revision": record.result_revision,
        }
        annotated = {"evidenceId": ref}
        if (
            ann.storage_state == ImageStorageState.VERIFIED
            and 0 < ann.size_bytes <= 16 * 1024 * 1024
        ):
            annotated.update(state="READY", sizeBytes=ann.size_bytes, sha256=ann.sha256)
            if ann.object_key:
                annotated["objectKey"] = ann.object_key
        else:
            if record.result_revision == 3:
                return None
            known = {
                "CAPTURE_INTERRUPTED",
                "EVIDENCE_QUEUE_FULL",
                "IMAGE_CAPTURE_FAILED",
                "STAGING_IO_ERROR",
                "IMAGE_HANDOVER_FAILED",
                "STAGING_QUOTA_EXCEEDED",
                "IMAGE_TOO_LARGE",
            }
            code = ann.last_error if ann.last_error in known else "IMAGE_UNAVAILABLE"
            if ann.size_bytes > 16 * 1024 * 1024:
                code = "IMAGE_TOO_LARGE"
            annotated.update(state="MISSING", errorCode=code)
    body["evidence"] = {"annotated": annotated}
    record.frozen_payload = json.dumps(body, separators=(",", ":"), allow_nan=False)
    record.evidence_ref = ref
    record.save(update_fields=("frozen_payload", "evidence_ref"))
    return body


def _queue_recovered_images(source: str, now: datetime, limit: int) -> None:
    verified = NodeEventImage.objects.filter(
        event_id=OuterRef("event_id"),
        kind=ImageKind.ANNOTATED_IMAGE,
        storage_state=ImageStorageState.VERIFIED,
        size_bytes__range=(1, 16 * 1024 * 1024),
        verified_at__gte=now - HORIZON,
    )
    missing = NodeEventRecord.objects.filter(
        source_type="PLATFORM",
        origin_key=source,
        result_protocol=2,
        result_revision=2,
        platform_state=EventPlatformState.ACKED,
        frozen_payload__contains='"state":"MISSING"',
    )
    ready = list(
        missing.filter(Exists(verified))
        .order_by("created_at", "event_id")
        .values_list("event_id", flat=True)[:limit]
    )
    missing.filter(event_id__in=ready).update(
        result_revision=3,
        platform_state=EventPlatformState.PENDING_EVIDENCE,
        frozen_payload=None,
        retry_count=0,
        next_retry_at=None,
        last_error=None,
    )


def _due(source: str, now: datetime, limit: int, revision: int) -> list[str]:
    confirmed = ResultRunOrigin.objects.filter(
        run_id=OuterRef("run_id"), source_key=source, running_confirmed=True
    )
    image = NodeEventImage.objects.filter(
        event_id=OuterRef("event_id"), kind=ImageKind.ANNOTATED_IMAGE
    ).exclude(storage_state__in=(ImageStorageState.CAPTURING, ImageStorageState.STAGED))
    queue = NodeEventRecord.objects.filter(
        source_type="PLATFORM",
        origin_key=source,
        result_protocol=2,
        result_revision=revision,
        platform_state__in=(EventPlatformState.PENDING_SEND, EventPlatformState.PENDING_EVIDENCE),
    )
    expiry = Q(created_at__lt=now - HORIZON)
    if revision == 2:
        expiry = Q(acked_at__lt=now - HORIZON)
    elif revision == 3:
        expiry = Q(~Exists(image.filter(verified_at__gte=now - HORIZON)))
    queue.filter(expiry).update(
        platform_state=EventPlatformState.FAILED, last_error="RESULT_REPLAY_EXPIRED"
    )
    eligible = Q(result_revision=1) | Q(frozen_payload__isnull=False) | Q(Exists(image))
    if revision == 2:
        eligible = eligible | Q(acked_at__lte=now - EVIDENCE_WAIT)
    due = (
        queue.filter(Exists(confirmed))
        .filter(Q(next_retry_at__isnull=True) | Q(next_retry_at__lte=now))
        .filter(eligible)
        .order_by("created_at", "event_id")
    )
    if revision > 1:
        return list(due.values_list("event_id", flat=True)[:limit])
    recent = list(
        due.filter(result_revision=1, created_at__gte=now - timedelta(minutes=1))
        .annotate(
            camera_position=Window(
                expression=RowNumber(),
                partition_by=[KT("result_metadata__cameraId")],
                order_by=[F("created_at").asc(), F("event_id").asc()],
            )
        )
        .order_by("camera_position", "created_at", "event_id")
        .values_list("event_id", flat=True)[: max(1, limit * 3 // 4)]
    )
    return recent + list(
        due.exclude(event_id__in=recent).values_list("event_id", flat=True)[: limit - len(recent)]
    )


def _outcome(record: NodeEventRecord, status: str, code: str, retry_after: int = 0) -> None:
    # Concurrent senders may replay the same bytes. A late response only affects that revision.
    qs = NodeEventRecord.objects.filter(
        event_id=record.event_id,
        result_revision=record.result_revision,
        frozen_payload=record.frozen_payload,
        platform_state__in=("PENDING_SEND", "PENDING_EVIDENCE"),
    )
    now = datetime.now(UTC)
    if status in ("ACCEPTED", "DUPLICATE"):
        if record.result_revision == 1 and record.evidence_ref:
            qs.update(
                platform_state="PENDING_EVIDENCE",
                result_revision=2,
                frozen_payload=None,
                retry_count=0,
                next_retry_at=None,
                last_error=None,
                acked_at=now,
            )
        else:
            qs.update(platform_state="ACKED", acked_at=now, last_error=None, next_retry_at=None)
    elif status in ("CONFLICT", "REJECTED"):
        qs.update(platform_state="CONFLICT" if status == "CONFLICT" else "FAILED", last_error=code)
    else:
        attempts = record.retry_count + 1
        delay = max(retry_after, random.uniform(1.0, min(300, 2 ** min(attempts, 9))))
        qs.update(
            next_retry_at=now + timedelta(seconds=delay), retry_count=attempts, last_error=code
        )


def send_batch(client: PlatformClient, source: str, limit: int, revision: int) -> int:
    limit = min(MAX_BATCH, max(1, limit))
    with db_session():
        now = datetime.now(UTC)
        if revision == 3:
            _queue_recovered_images(source, now, limit)
        ids = _due(source, now, limit, revision)
    records: list[NodeEventRecord] = []
    items: list[dict[str, Any]] = []
    body_bytes = 64
    if not ids:
        return 0
    with db_session(), transaction.atomic():
        locked = {
            row.event_id: row
            for row in NodeEventRecord.objects.select_for_update()
            .filter(event_id__in=ids)
            .order_by("event_id")
        }
        images = {
            row.event_id: row
            for row in NodeEventImage.objects.filter(
                event_id__in=ids, kind=ImageKind.ANNOTATED_IMAGE
            )
        }
        for event_id in ids:
            record = locked.get(event_id)
            if record is None:
                continue
            if record.result_revision != revision or record.platform_state not in (
                "PENDING_SEND",
                "PENDING_EVIDENCE",
            ):
                continue
            try:
                body = _freeze(record, images.get(event_id))
            except (TypeError, ValueError):
                _outcome(record, "REJECTED", "RESULT_PAYLOAD_INVALID")
                continue
            if body is None:
                continue
            next_bytes = len(json.dumps(body).encode()) + 2
            if next_bytes + 64 > MAX_BYTES:
                _outcome(record, "REJECTED", "RESULT_ITEM_TOO_LARGE")
                continue
            if body_bytes + next_bytes > MAX_BYTES:
                break
            body_bytes += next_bytes
            items.append(body)
            records.append(record)
    if not items:
        return 0
    outcomes = _post_revisions(client, items)
    count = 0
    with db_session(), transaction.atomic():
        for index, record in enumerate(records):
            status, code, delay = outcomes[index]
            _outcome(record, status, code, delay)
            count += status in ("ACCEPTED", "DUPLICATE")
    return count


def _post_revisions(
    client: PlatformClient, items: list[dict[str, Any]]
) -> list[tuple[str, str, int]]:
    try:
        raw = json.loads(client.result_batch(items))
        replies = raw.get("data", {}).get("items")
        if not isinstance(replies, list):
            raise ValueError("invalid result acknowledgement")
        outcomes = [("RETRY", "RESULT_ACK_MISSING", 0)] * len(items)
        seen = set()
        for reply in replies:
            index = reply.get("index") if isinstance(reply, dict) else None
            if type(index) is not int or not (0 <= index < len(items)) or index in seen:
                raise ValueError("invalid result acknowledgement index")
            if (
                reply.get("eventId") != items[index]["eventId"]
                or reply.get("revision") != items[index]["revision"]
            ):
                raise ValueError("unexpected result acknowledgement identity")
            seen.add(index)
            outcomes[index] = (
                str(reply.get("status", "RETRY")),
                str(reply.get("code") or "RESULT_ACK_INVALID")[:128],
                0,
            )
        return outcomes
    except RejectedRequest as exc:
        if exc.status == 413 and len(items) > 1:
            middle = len(items) // 2
            return _post_revisions(client, items[:middle]) + _post_revisions(client, items[middle:])
        status = "REJECTED" if exc.status in (400, 413) else "RETRY"
        return [(status, f"HTTP_{exc.status}", exc.retry_after)] * len(items)
    except (ValueError, AttributeError, OSError, http.client.HTTPException) as exc:
        return [("RETRY", type(exc).__name__, 0)] * len(items)
