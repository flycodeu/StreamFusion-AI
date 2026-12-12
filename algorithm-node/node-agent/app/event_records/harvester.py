"""Shared runtime event harvester for both local and platform tasks."""

from __future__ import annotations

import hashlib
import json
import logging
import threading
from collections.abc import Callable
from datetime import UTC, datetime
from functools import partial
from pathlib import Path
from typing import Any

from app.archive.uploader import enforce_staging_quota, process_pending_images
from app.config.profile import PROJECT_DIR
from app.config.settings import Settings
from app.core.enums import EventSourceType
from app.event_records.handover_images import atomic_copy_bytes
from app.event_records.models import ResultRunOrigin
from app.event_records.polling import poll_events
from app.event_records.repository import (
    EventHandoverConflict,
    EventHandoverError,
    ingest_runtime_delivery,
)
from app.event_records.video import stage_video
from app.supervision.runtime_client import RuntimeClient, RuntimeUnavailable
from app.tasks.db import db_session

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


def _quarantine(settings: Settings, event_id: str, reason: str) -> bool:
    directory = settings.work_dir / "event-quarantine"
    target = directory / (hashlib.sha256(event_id.encode()).hexdigest() + ".json")
    try:
        if target.exists():
            return True
        directory.mkdir(parents=True, exist_ok=True)
        if sum(1 for _ in directory.glob("*.json")) >= _MAX_POISON_TRACKED:
            return False
        atomic_copy_bytes(
            target,
            json.dumps(
                {
                    "eventId": event_id[:128],
                    "reason": reason[:256],
                    "recordedAt": datetime.now(UTC).isoformat(),
                }
            ).encode(),
        )
        return True
    except OSError:
        return False


def _allowed_staging_roots(settings: Settings) -> list[Path]:
    roots = [
        (settings.work_dir / "evidence-staging").resolve(),
        (Path(PROJECT_DIR).parent / "runtime/.run/evidence-staging").resolve(),
    ]
    if settings.runtime_staging_dir is not None:
        roots.append(settings.runtime_staging_dir.resolve())
    return roots


async def collect_runtime_events(settings: Settings, on_progress: Callable[[], None]) -> None:
    """One collector per node, including standalone mode and periods without a platform lease."""
    step = partial(
        harvest_runtime_events, settings, RuntimeClient(settings), upload_images=False, waiting={}
    )
    await poll_events(settings.node_id, step, on_progress=on_progress)


def _acknowledge(runtime: RuntimeClient, event_id: str) -> bool:
    try:
        return runtime.ack_event(event_id)
    except RuntimeUnavailable:
        return False


def harvest_runtime_events(
    settings: Settings,
    runtime_client: RuntimeClient,
    *,
    upload_images: bool = True,
    waiting: dict[str, str] | None = None,
) -> int:
    """Report handover progress, retaining only current-page items waiting for capture or ACK."""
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
        previous = waiting.copy() if waiting else {}
        if waiting is not None:
            waiting.clear()
        if not deliveries and not upload_images:
            return 0
        agent_staging = settings.work_dir / "agent-evidence-staging"
        allowed_roots = _allowed_staging_roots(settings)
        bucket = settings.s3_bucket.strip() or "node-evidence"

        for delivery in deliveries:
            event_id = delivery.get("eventId")
            if not isinstance(event_id, str) or not event_id:
                continue
            provisional = delivery.get("capturePending") is True
            pending = provisional or delivery.get("videoPending") is True
            # JSON distinguishes a numeric taskVersion from a boolean with the same Python value.
            snapshot = (
                json.dumps(delivery, sort_keys=True, separators=(",", ":"))
                if waiting is not None
                else ""
            )
            if waiting is not None and previous.get(event_id) == snapshot:
                if pending or not _acknowledge(runtime_client, event_id):
                    waiting[event_id] = snapshot
                else:
                    ingested += 1
                continue
            assignment_id = str(delivery.get("assignmentId") or "")
            source_type = (
                EventSourceType.LOCAL.value
                if assignment_id.startswith("local-")
                else EventSourceType.PLATFORM.value
            )
            if provisional:
                with db_session():
                    eligible = (
                        source_type == EventSourceType.PLATFORM
                        and ResultRunOrigin.objects.filter(
                            run_id=delivery.get("runId", ""), protocol=2
                        ).exists()
                    )
                if not eligible:
                    continue
            try:
                event = ingest_runtime_delivery(
                    delivery,
                    agent_staging_dir=agent_staging,
                    allowed_runtime_staging_dirs=allowed_roots,
                    bucket=bucket,
                    source_type=source_type,
                )
                if not pending and "video" in delivery:
                    stage_video(settings, event, delivery["video"], allowed_roots)
                ingested += 1
                _POISON_COUNTS.pop(event_id, None)
                if (pending or not _acknowledge(runtime_client, event_id)) and waiting is not None:
                    waiting[event_id] = snapshot
            except BlockingIOError:
                # Quota cleanup owns this directory. Retry without ACK or poison accounting.
                continue
            except EventHandoverConflict as exc:
                LOG.warning("Conflicting runtime event handover eventId=%s error=%s", event_id, exc)
                _POISON_COUNTS.pop(event_id, None)
                if not pending and _quarantine(settings, event_id, str(exc)):
                    _acknowledge(runtime_client, event_id)
            except EventHandoverError as exc:
                attempts = _record_poison_attempt(event_id)
                if attempts >= _MAX_HANDOVER_RETRIES:
                    if pending:
                        continue
                    LOG.error(
                        "Quarantining invalid runtime event eventId=%s after %d failures: %s",
                        event_id,
                        attempts,
                        exc,
                    )
                    if not _quarantine(settings, event_id, str(exc)):
                        LOG.error("Failed to persist event quarantine eventId=%s", event_id)
                        continue
                    if _acknowledge(runtime_client, event_id):
                        _POISON_COUNTS.pop(event_id, None)
                else:
                    LOG.warning(
                        "Invalid runtime event delivery eventId=%s attempt=%d/%d error=%s",
                        event_id,
                        attempts,
                        _MAX_HANDOVER_RETRIES,
                        exc,
                    )

    finally:
        _HARVEST_LOCK.release()
    if upload_images:
        process_pending_images(settings)
        enforce_staging_quota(settings)
    return ingested
