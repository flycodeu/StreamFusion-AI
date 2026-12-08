"""Shared runtime event harvester for both local and platform tasks."""

from __future__ import annotations

import logging
import threading
from pathlib import Path
from typing import Any

from app.archive.uploader import enforce_staging_quota, process_pending_images
from app.config.profile import PROJECT_DIR
from app.config.settings import Settings
from app.core.enums import EventSourceType
from app.event_records.repository import (
    EventHandoverConflict,
    EventHandoverError,
    ingest_runtime_delivery,
)
from app.supervision.runtime_client import RuntimeClient, RuntimeUnavailable

LOG = logging.getLogger("streamfusion.event_harvester")
_HARVEST_LOCK = threading.Lock()
_POISON_COUNTS: dict[str, int] = {}
_MAX_HANDOVER_RETRIES = 3
_MAX_POISON_TRACKED = 1024


def _record_poison_attempt(event_id: str) -> int:
    count = _POISON_COUNTS.get(event_id, 0) + 1
    if event_id not in _POISON_COUNTS and len(_POISON_COUNTS) >= _MAX_POISON_TRACKED:
        oldest_key = next(iter(_POISON_COUNTS))
        _POISON_COUNTS.pop(oldest_key, None)
    _POISON_COUNTS[event_id] = count
    return count


def _allowed_staging_roots(settings: Settings) -> list[Path]:
    roots = [
        (settings.work_dir / "evidence-staging").resolve(),
        (Path(PROJECT_DIR).parent / "runtime/.run/evidence-staging").resolve(),
    ]
    if settings.runtime_staging_dir is not None:
        roots.append(settings.runtime_staging_dir.resolve())
    return roots


def harvest_runtime_events(
    settings: Settings,
    runtime_client: RuntimeClient,
    *,
    upload_images: bool = True,
) -> int:
    """Pull pending deliveries from runtime, persist to MySQL + staging, ack, and upload images."""
    if not _HARVEST_LOCK.acquire(blocking=False):
        return 0
    ingested = 0
    try:
        try:
            raw_deliveries = runtime_client.list_pending_events()
        except RuntimeUnavailable:
            return 0
        deliveries: list[dict[str, Any]] = (
            raw_deliveries if isinstance(raw_deliveries, list) else []
        )
        agent_staging = settings.work_dir / "agent-evidence-staging"
        allowed_roots = _allowed_staging_roots(settings)
        bucket = settings.s3_bucket.strip() or "node-evidence"

        for delivery in deliveries:
            event_id = delivery.get("eventId")
            if not isinstance(event_id, str) or not event_id:
                continue
            assignment_id = str(delivery.get("assignmentId") or "")
            source_type = (
                EventSourceType.LOCAL.value
                if assignment_id.startswith("local-")
                else EventSourceType.PLATFORM.value
            )
            try:
                ingest_runtime_delivery(
                    delivery,
                    agent_staging_dir=agent_staging,
                    allowed_runtime_staging_dirs=allowed_roots,
                    bucket=bucket,
                    source_type=source_type,
                )
                ingested += 1
                _POISON_COUNTS.pop(event_id, None)
                try:
                    runtime_client.ack_event(event_id)
                except RuntimeUnavailable:
                    pass
            except EventHandoverConflict as exc:
                LOG.warning(
                    "Conflicting runtime event handover eventId=%s error=%s", event_id, exc
                )
                _POISON_COUNTS.pop(event_id, None)
                try:
                    runtime_client.ack_event(event_id)
                except RuntimeUnavailable:
                    pass
            except EventHandoverError as exc:
                attempts = _record_poison_attempt(event_id)
                if attempts >= _MAX_HANDOVER_RETRIES:
                    LOG.error(
                        "Quarantining invalid runtime event eventId=%s after %d failures: %s",
                        event_id,
                        attempts,
                        exc,
                    )
                    try:
                        runtime_client.ack_event(event_id)
                    except RuntimeUnavailable:
                        pass
                    else:
                        _POISON_COUNTS.pop(event_id, None)
                else:
                    LOG.warning(
                        "Invalid runtime event delivery eventId=%s attempt=%d/%d error=%s",
                        event_id,
                        attempts,
                        _MAX_HANDOVER_RETRIES,
                        exc,
                    )

        if upload_images:
            process_pending_images(settings)
        if ingested > 0 or upload_images:
            enforce_staging_quota(settings)
        return ingested
    finally:
        _HARVEST_LOCK.release()
