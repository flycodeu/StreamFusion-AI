"""Lifetime counters and bounded rolling rates for a shared inference process."""

from __future__ import annotations

from collections import deque
from collections.abc import Sequence
from dataclasses import dataclass, field
from datetime import UTC, datetime, timedelta
from math import ceil
from threading import Lock
from time import monotonic
from typing import Any

from app.sampling.frame_limit import FrameLimit
from app.worker.binding_setup import PreparedBinding

_WINDOW_SECONDS = 60.0


def _p95(values: list[float]) -> float | None:
    if not values:
        return None
    return round(sorted(values)[ceil(0.95 * len(values)) - 1], 2)


@dataclass
class ModelMetrics:
    """One sample per backend call, even for multiple bindings of the same frame."""

    provider: str
    load_count: int
    calls: int = 0
    failures: int = 0
    # Bounded even for an unexpectedly fast CPU model.
    timings: deque[tuple[float, float, float]] = field(default_factory=lambda: deque(maxlen=16384))
    started: float = field(default_factory=monotonic)

    def record(self, queue_ms: float, inference_ms: float, failed: bool) -> None:
        self.calls += 1
        self.failures += int(failed)
        self.timings.append((monotonic(), queue_ms, inference_ms))

    def snapshot(self) -> dict[str, Any]:
        now = monotonic()
        while self.timings and self.timings[0][0] < now - _WINDOW_SECONDS:
            self.timings.popleft()
        span = min(_WINDOW_SECONDS, max(1.0, now - self.started))
        return {
            "provider": self.provider,
            "calls": self.calls,
            "failures": self.failures,
            "queueP95Ms": _p95([s[1] for s in self.timings]),
            "inferenceP95Ms": _p95([s[2] for s in self.timings]),
            "throughputFps": round(len(self.timings) / span, 3),
            "loadCount": self.load_count,
        }


@dataclass
class _Binding:
    spec: PreparedBinding
    selected: int = 0
    observed: int = 0
    no_frame: int = 0
    gap: int = 0
    replaced: int = 0
    expired: int = 0
    failures: int = 0
    last_observed: str | None = None
    completions: deque[float] = field(default_factory=lambda: deque(maxlen=4096))
    timings: deque[tuple[float, float, float]] = field(default_factory=lambda: deque(maxlen=4096))
    # At most 60 business samples/s per binding, independent of tracking frequency.
    drops: deque[tuple[datetime, bool]] = field(default_factory=lambda: deque(maxlen=4096))

    def recent_drops(self, since: datetime, observing: bool) -> tuple[int, int]:
        if not observing:
            self.drops.clear()
        while self.drops and self.drops[0][0] < since:
            self.drops.popleft()
        expired = sum(flag for _, flag in self.drops)
        return len(self.drops) - expired, expired


class RunMetrics:
    """Observe completed business frames, not scheduler selections or alert counts."""

    def __init__(self, bindings: dict[str, PreparedBinding]) -> None:
        self._rows = {bid: _Binding(binding) for bid, binding in bindings.items()}
        self._lock = Lock()
        self._last = datetime.now(UTC)
        self._active = 0.0
        self._session: str | None = None
        self._frame_at = 0.0
        self._limit: FrameLimit | None = None
        self._recent: deque[tuple[datetime, datetime]] = deque(maxlen=256)

    def _advance(self, now: datetime, windows: Sequence[tuple[datetime, datetime]]) -> None:
        # Binding rates are calculated only over scheduled time. Merge overlapping windows.
        start = self._last
        if now <= start:
            return
        for left, right in sorted(windows):
            a, b = max(left, start), min(right, now)
            if b <= a:
                continue
            self._active += (b - a).total_seconds()
            if self._recent and self._recent[-1][1] == a:
                a = self._recent.pop()[0]
            self._recent.append((a, b))
            start = b
        self._last = now
        # Count full elapsed slots only. After a decoded frame, allow the next sample
        # one period to arrive. The PTS scheduler can identify the same gap on recovery.
        for bid, row in self._rows.items():
            if self._limit is not None and self._limit.complete(bid):
                row.gap = 0
                continue
            elapsed = int((self._active - self._frame_at) * row.spec.infer_fps)
            row.gap = max(row.gap, elapsed - int(self._session is not None))

    def frame(
        self,
        session: str,
        windows: Sequence[tuple[datetime, datetime]],
        limit: FrameLimit | None = None,
    ) -> None:
        with self._lock:
            self._advance(datetime.now(UTC), windows)
            if self._limit is not limit or session != self._session:
                for row in self._rows.values():
                    row.drops.clear()
            self._limit = limit
            if session != self._session:
                # New sources reset PTS, so they cannot account for the previous gap.
                for row in self._rows.values():
                    row.no_frame += row.gap
                    row.gap = 0
                self._session = session
            self._frame_at = self._active

    def selected(self, bid: str, skipped: int) -> None:
        with self._lock:
            row = self._rows[bid]
            row.selected += 1
            row.no_frame += max(row.gap, skipped)
            row.gap = 0

    def dropped(self, ids: tuple[str, ...], *, expired: bool) -> None:
        with self._lock:
            now = datetime.now(UTC)
            for bid in ids:
                row = self._rows[bid]
                row.drops.append((now, expired))
                if expired:
                    row.expired += 1
                else:
                    row.replaced += 1

    def completed(
        self, bid: str, frame_ts: str, ok: bool, queue_ms: float, inference_ms: float
    ) -> None:
        with self._lock:
            row = self._rows[bid]
            row.timings.append((monotonic(), queue_ms, inference_ms))
            if ok:
                row.observed += 1
                row.completions.append(monotonic())
                row.last_observed = frame_ts
            else:
                row.failures += 1

    def snapshot(
        self, windows: Sequence[tuple[datetime, datetime]]
    ) -> dict[str, list[dict[str, Any]]]:
        by_model: dict[str, list[dict[str, Any]]] = {}
        with self._lock:
            now = datetime.now(UTC)
            self._advance(now, windows)
            wall_cutoff = now - timedelta(seconds=_WINDOW_SECONDS)
            while self._recent and self._recent[0][1] <= wall_cutoff:
                self._recent.popleft()
            seconds = sum(
                (end - max(start, wall_cutoff)).total_seconds() for start, end in self._recent
            )
            cutoff = monotonic() - _WINDOW_SECONDS
            in_window = any(left <= now < right for left, right in windows)
            # Keep overlapping lease renewals continuous, but never bridge a closed window.
            since = max(wall_cutoff, self._recent[-1][0]) if self._recent else wall_cutoff
            for bid, row in self._rows.items():
                while row.completions and row.completions[0] < cutoff:
                    row.completions.popleft()
                while row.timings and row.timings[0][0] < cutoff:
                    row.timings.popleft()
                missing = row.no_frame + row.gap
                progress: dict[str, int] = {}
                observing = in_window
                if self._limit is not None:
                    count = self._limit.completed_count(bid)
                    progress = {"frameTarget": self._limit.target, "frameObserved": count}
                    observing = (
                        in_window and self._limit.contains(now) and count < self._limit.target
                    )
                replaced, expired = row.recent_drops(since, observing)
                by_model.setdefault(row.spec.model_key, []).append(
                    {
                        "bindingId": bid,
                        "inWindow": observing,
                        **progress,
                        "targetFps": row.spec.infer_fps,
                        "trackFps": row.spec.track_fps,
                        "actualFps": round(len(row.completions) / max(seconds, 1.0), 3),
                        "expected": row.selected + missing,
                        "observed": row.observed,
                        "replaced": row.replaced,
                        "expired": row.expired,
                        "recentReplaced": replaced,
                        "recentExpired": expired,
                        "failures": row.failures,
                        "noFrame": missing,
                        "queueP95Ms": _p95([s[1] for s in row.timings]),
                        "inferenceP95Ms": _p95([s[2] for s in row.timings]),
                        "lastObservedAt": row.last_observed,
                    }
                )
        return by_model
