"""One ONNX instance per compatible model, with fair single-frame execution."""

from __future__ import annotations

import logging
from collections import OrderedDict
from collections.abc import Callable
from concurrent.futures import Future
from dataclasses import dataclass, field
from datetime import datetime
from threading import Condition, Event, Lock, Thread
from time import monotonic
from typing import TYPE_CHECKING, Any

from app.inference.types import InferenceResult
from app.worker.inference_metrics import ModelMetrics, RunMetrics

if TYPE_CHECKING:
    import numpy as np
    from numpy.typing import NDArray

    from app.inference.backends.base import DetectorBackend
    from app.sampling.frame_limit import FrameLimit

LOG = logging.getLogger("streamfusion.worker.model_pool")
type _Slot = tuple[str, str]


@dataclass
class _Instance:
    signature: tuple[str, ...]
    loading_since: float = field(default_factory=monotonic)
    backend: Future[DetectorBackend] = field(default_factory=Future)
    owners: set[str] = field(default_factory=set)
    stats: ModelMetrics | None = None


@dataclass
class _Run:
    stats: RunMetrics
    windows: Callable[[], tuple[tuple[datetime, datetime], ...]]
    ready: Event = field(default_factory=Event)
    last_served: dict[str, int] = field(default_factory=dict)


@dataclass(slots=True)
class FrameRequest:
    run_id: str
    key: str
    session_id: str
    index: int
    pts: float
    captured: datetime
    raw: NDArray[np.uint8]
    rgb: NDArray[np.uint8]
    confidence: float
    due: tuple[str, ...]
    tracking: tuple[str, ...]
    valid: Callable[[], bool]
    queued: float = field(default_factory=monotonic)
    queue_ms: float = 0.0
    inference_ms: float = 0.0
    limit: FrameLimit | None = None

    def discard(self, stats: RunMetrics, *, expired: bool) -> None:
        if self.limit is not None:
            self.limit.finish(self.due, False)
        stats.dropped(self.due, expired=expired)

    @property
    def slot(self) -> _Slot:
        return self.run_id, self.key


class ModelPool:
    """Only the execution thread invokes detect. Run threads own all downstream work."""

    def __init__(self) -> None:
        self._changed = Condition()
        self._execution = Lock()
        self._closed = False
        self._models: dict[str, _Instance] = {}
        self._runs: dict[str, _Run] = {}
        self._loads: OrderedDict[str, int] = OrderedDict()
        # At most one waiting frame and one executing/returning frame per admitted slot.
        self._pending: OrderedDict[_Slot, FrameRequest] = OrderedDict()
        self._completed: dict[_Slot, tuple[FrameRequest, InferenceResult]] = {}
        self._executing: _Slot | None = None
        self._started = 0.0
        self._turn = 0
        self._worker = Thread(name="shared-inference", target=self._execute, daemon=True)
        self._worker.start()

    def acquire(
        self,
        run_id: str,
        key: str,
        signature: tuple[str, ...],
        factory: Callable[[], DetectorBackend],
    ) -> DetectorBackend:
        with self._changed:
            if self._closed:
                raise RuntimeError("inference pool stopped")
            instance = self._models.get(key)
            owner = instance is None
            if instance is None:
                instance = self._models[key] = _Instance(signature)
            elif instance.signature != signature:
                raise ValueError("incompatible model configuration for shared instance")
            instance.owners.add(run_id)

        if owner:
            backend: DetectorBackend | None = None
            try:
                backend = factory()
                backend.load()
                # ONNX warmup also invokes detect. Keep it out of another model's live call.
                with self._execution:
                    warm = backend.warmup()
                with self._changed:
                    self._loads[key] = self._loads.get(key, 0) + 1
                    self._loads.move_to_end(key)
                    if len(self._loads) > 256:
                        self._loads.popitem(last=False)
                    instance.stats = ModelMetrics(
                        getattr(warm, "provider", "unknown"), self._loads[key]
                    )
                instance.backend.set_result(backend)
            except Exception as exc:
                instance.backend.set_exception(exc)
                if backend is not None:
                    backend.close()
        return instance.backend.result(timeout=30)

    def register(
        self,
        run_id: str,
        stats: RunMetrics,
        windows: Callable[[], tuple[tuple[datetime, datetime], ...]],
    ) -> None:
        with self._changed:
            self._runs[run_id] = _Run(stats, windows)

    def metrics_for(self, run_id: str) -> dict[str, Any] | None:
        with self._changed:
            entry = self._runs.get(run_id)
            if entry is None:
                return None
        rows = entry.stats.snapshot(entry.windows())
        models = []
        with self._changed:
            for key, bindings in rows.items():
                instance = self._models.get(key)
                if not instance or not instance.stats or run_id not in instance.owners:
                    continue
                code, sha = key.split(":", 1)
                models.append(
                    {
                        "modelCode": code,
                        "sha256": sha,
                        "bindings": bindings,
                        "waiting": sum(k == key for _, k in self._pending),
                        "inFlight": int(self._executing is not None and self._executing[1] == key),
                        **instance.stats.snapshot(),
                    }
                )
        return {"type": "metrics", "models": models}

    def submit(self, job: FrameRequest) -> None:
        with self._changed:
            if self._closed or job.run_id not in self._runs:
                raise RuntimeError("run is not active")
            stats = self._runs[job.run_id].stats
            old = self._pending.get(job.slot)
            if old is not None:
                expired = not old.valid()
                # Do not displace a rare business sample with a tracking-only frame.
                if not expired and not set(old.due).issubset(job.due):
                    job.discard(stats, expired=False)
                    return
                old.discard(stats, expired=expired)
            self._pending[job.slot] = job  # replacement preserves queue order
            self._changed.notify_all()

    def take(self, run_id: str) -> tuple[FrameRequest, InferenceResult] | None:
        with self._changed:
            run = self._runs.get(run_id)
        if not run or not run.ready.wait(timeout=0.2):
            return None
        with self._changed:
            for slot in self._completed:
                if slot[0] == run_id:
                    return self._completed[slot]
            run.ready.clear()
            return None

    def acknowledge(self, job: FrameRequest) -> None:
        with self._changed:
            self._completed.pop(job.slot, None)
            self._changed.notify_all()

    def drain(self, run_id: str, *, cancel: bool, timeout: float) -> bool:
        """Retire a source session before touching its tracker, preview and event engine."""
        with self._changed:
            if cancel:
                for slot in list(self._pending):
                    if slot[0] == run_id:
                        pending = self._pending.pop(slot)
                        pending.discard(self._runs[run_id].stats, expired=True)
            return self._changed.wait_for(
                lambda: (
                    (self._executing is None or self._executing[0] != run_id)
                    and not any(r == run_id for r, _ in self._completed)
                    and not any(r == run_id for r, _ in self._pending)
                ),
                timeout=timeout,
            )

    def release(self, run_id: str) -> None:
        retired: list[_Instance] = []
        with self._changed:
            self._runs.pop(run_id, None)
            for slots in (self._pending, self._completed):
                for slot in list(slots):
                    if slot[0] == run_id:
                        slots.pop(slot)
            for key, instance in list(self._models.items()):
                instance.owners.discard(run_id)
                if not instance.owners and (self._executing is None or self._executing[1] != key):
                    retired.append(self._models.pop(key))
            self._changed.notify_all()
        for instance in retired:
            if instance.backend.done() and instance.backend.exception() is None:
                instance.backend.result().close()

    def inference_stalled(self, timeout: float) -> bool:
        with self._changed:
            now = monotonic()
            if self._executing is not None and now - self._started >= timeout:
                return True
            return any(
                not item.backend.done() and now - item.loading_since >= timeout
                for item in self._models.values()
            )

    def close(self) -> None:
        with self._changed:
            self._closed = True
            self._changed.notify_all()
        self._worker.join(timeout=2.0)

    def _next(self) -> FrameRequest | None:
        with self._changed:
            while not self._closed:
                # Synchronized cameras can refill in the same order every tick. Rotate
                # among ready slots by their last turn, retaining arrival order for ties.
                slot = min(
                    (s for s in self._pending if s not in self._completed),
                    key=lambda s: self._runs[s[0]].last_served.get(s[1], 0),
                    default=None,
                )
                if slot is not None:
                    self._executing = slot
                    self._started = monotonic()
                    self._turn += 1
                    self._runs[slot[0]].last_served[slot[1]] = self._turn
                    return self._pending.pop(slot)
                self._changed.wait()
            return None

    def _execute(self) -> None:
        while (job := self._next()) is not None:
            self._detect(job)
            del job  # Do not pin a frame while waiting for more work.

    def _detect(self, job: FrameRequest) -> None:
        with self._changed:
            instance = self._models[job.key]
        result: InferenceResult | None = None
        try:
            with self._execution:
                started = monotonic()
                if job.valid():
                    backend = instance.backend.result(timeout=1.0)
                    result = backend.detect(
                        job.rgb, frame_index=job.index, conf_threshold=job.confidence
                    )
        except Exception as exc:
            code, sha = job.key.split(":", 1)
            LOG.error("Detection failed for %s: %s", code, type(exc).__name__)
            result = InferenceResult(
                "LOAD_ERROR",
                code,
                sha,
                "onnxruntime",
                "unknown",
                job.index,
                0.0,
                error_reason=type(exc).__name__,
            )
        finished = monotonic()
        with self._changed:
            self._executing = None
            if result is not None and instance.stats is not None:
                job.queue_ms = (started - job.queued) * 1000
                job.inference_ms = (finished - started) * 1000
                instance.stats.record(job.queue_ms, job.inference_ms, result.status != "OK")
            if job.run_id in self._runs:
                if result is not None:
                    self._completed[job.slot] = job, result
                    self._runs[job.run_id].ready.set()
                else:
                    job.discard(self._runs[job.run_id].stats, expired=True)
            retired = not instance.owners
            if retired:
                self._models.pop(job.key)
            self._changed.notify_all()
        if retired:
            instance.backend.result().close()
