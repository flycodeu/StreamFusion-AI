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
        self._order: deque[str] = deque()
        self._acked: deque[str] = deque(maxlen=max(self._page_size * 2, int(ack_cache_size)))
        self._has_disk_backlog = False

    def load_initial(self) -> None:
        with self._lock:
            EvidencePackager.recover_intents(self._staging_dir)
            self._refill_from_disk()

    def recover_finished_run(self, run_id: str) -> None:
        with self._lock:
            EvidencePackager.recover_intents(self._staging_dir, run_id)
            self._refill_from_disk()

    def enqueue(self, delivery: dict[str, Any]) -> None:
        event_id = delivery.get("eventId")
        if not isinstance(event_id, str) or not event_id:
            return
        with self._lock:
            if event_id in self._acked:
                return
            if event_id in self._pending:
                if self._pending[event_id].get("capturePending") and not delivery.get(
                    "capturePending"
                ):
                    self._pending[event_id] = delivery
                return
            if len(self._order) >= self._page_size:
                # Event is already persisted in EvidencePackager staging on disk; do not drop
                # older unacked entries or overwrite blindly. Mark backlog for low-watermark refill.
                self._has_disk_backlog = True
                return
            self._pending[event_id] = delivery
            self._order.append(event_id)

    def ack(self, event_id: str) -> bool:
        with self._lock:
            if self._pending.get(event_id, {}).get("capturePending"):
                return False
            existed = self._pending.pop(event_id, None) is not None
            if existed:
                try:
                    self._order.remove(event_id)
                except ValueError:
                    pass
            if event_id not in self._acked:
                self._acked.append(event_id)
            EvidencePackager.mark_acked(self._staging_dir, event_id)
            if self._has_disk_backlog and len(self._order) <= self._refill_threshold:
                self._refill_from_disk()
            return existed

    def list_pending(
        self, *, limit: int | None = None, include_intents: bool = False
    ) -> list[dict[str, Any]]:
        with self._lock:
            if self._has_disk_backlog and len(self._order) <= self._refill_threshold:
                self._refill_from_disk()
            items = [self._pending[eid] for eid in self._order if eid in self._pending]
            if not include_intents:
                items = [item for item in items if not item.get("capturePending")]
            if limit is not None:
                return items[: max(1, int(limit))]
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
                if self._pending[eid].get("capturePending"):
                    self._pending[eid] = delivery
                continue
            if len(self._order) < self._page_size:
                self._pending[eid] = delivery
                self._order.append(eid)
            else:
                more_available = True
                break
        self._has_disk_backlog = more_available
