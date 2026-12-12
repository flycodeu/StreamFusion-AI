"""Disk-backed bounded pending event delivery queue for worker supervisor."""

from __future__ import annotations

import threading
from collections import deque
from pathlib import Path
from typing import Any

from app.evidence.packager import EvidencePackager


class PendingEventQueue:
    """Keeps an in-memory delivery page and refills from disk when overflowed."""

    def __init__(
        self,
        staging_dir: Path,
        *,
        page_size: int = 512,
        ack_cache_size: int = 4096,
    ) -> None:
        self._staging_dir = staging_dir
        self._page_size = max(1, int(page_size))
        self._refill_threshold = self._page_size // 2
        self._lock = threading.Lock()
        self._pending: dict[str, dict[str, Any]] = {}
        self._offered: set[str] = set()
        self._acked: deque[str] = deque(maxlen=max(self._page_size * 2, int(ack_cache_size)))
        self._has_disk_backlog = False

    def load_initial(self) -> None:
        with self._lock:
            EvidencePackager.recover_intents(self._staging_dir)
            self._refill_from_disk()

    def recover_finished_run(self, run_id: str) -> None:
        with self._lock:
            # Recovered receipts can sort behind a full page of older files.
            EvidencePackager.recover_intents(self._staging_dir, run_id, on_recovered=self._refresh)
            self._refill_from_disk()

    def _refresh(self, delivery: dict[str, Any]) -> None:
        """Advance an existing entry without replaying older capture or video metadata."""
        event_id = delivery.get("eventId")
        if not isinstance(event_id, str) or event_id not in self._pending:
            return
        current = self._pending[event_id]
        if (current.get("capturePending") and not delivery.get("capturePending")) or (
            current.get("videoPending") and delivery.get("video")
        ):
            self._pending[event_id] = delivery
            self._offered.discard(event_id)

    def enqueue(self, delivery: dict[str, Any]) -> None:
        event_id = delivery.get("eventId")
        if not isinstance(event_id, str) or not event_id:
            return
        with self._lock:
            if event_id in self._acked:
                return
            if event_id in self._pending:
                self._refresh(delivery)
                return
            if len(self._pending) >= self._page_size:
                # Both items are durable. Only a previously offered, unfinished capture
                # may yield its slot until the worker reports progress or the page refills.
                self._has_disk_backlog = True
                if not self._offered:
                    return
                del self._pending[self._offered.pop()]
            self._pending[event_id] = delivery

    def ack(self, event_id: str) -> bool:
        with self._lock:
            pending = self._pending.get(event_id)
            if pending is None or pending.get("capturePending") or pending.get("videoPending"):
                return False
            del self._pending[event_id]
            self._acked.append(event_id)
            EvidencePackager.mark_acked(self._staging_dir, event_id)
            if self._has_disk_backlog and len(self._pending) <= self._refill_threshold:
                self._refill_from_disk()
            return True

    def list_pending(
        self, *, limit: int | None = None, include_intents: bool = False
    ) -> list[dict[str, Any]]:
        with self._lock:
            if self._has_disk_backlog and len(self._pending) <= self._refill_threshold:
                self._refill_from_disk()
            items = [
                item
                for item in self._pending.values()
                if include_intents or not item.get("capturePending")
            ]
            if limit is not None:
                # Offer new and changed deliveries before repeating a long post-roll.
                # Stable ordering avoids churning the Agent's cache on idle polls.
                items.sort(key=lambda item: item["eventId"] in self._offered)
                items = items[: max(1, int(limit))]
            self._offered.update(
                item["eventId"]
                for item in items
                if item.get("capturePending") or item.get("videoPending")
            )
            return items

    def _refill_from_disk(self) -> None:
        scan_limit = self._page_size * 2 + 1
        unacked = EvidencePackager.load_unacked(self._staging_dir, limit=scan_limit)
        more_available = len(unacked) >= scan_limit
        for delivery in unacked:
            eid = delivery.get("eventId")
            if not isinstance(eid, str) or not eid or eid in self._acked:
                continue
            if eid in self._pending:
                self._refresh(delivery)
                continue
            if len(self._pending) < self._page_size:
                self._pending[eid] = delivery
            else:
                more_available = True
                break
        self._has_disk_backlog = more_available
