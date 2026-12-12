"""Per-run interface between independent decoders and the shared ONNX lane."""

from __future__ import annotations

import logging
from collections.abc import Callable, Sequence
from datetime import UTC, datetime
from functools import partial
from threading import Event, Thread
from time import monotonic
from typing import TYPE_CHECKING

from app.core.time_utils import utc_now_iso
from app.worker.inference_metrics import RunMetrics
from app.worker.model_pool import FrameRequest, ModelPool

if TYPE_CHECKING:
    import numpy as np
    from numpy.typing import NDArray

    from app.decoding.decoder import DecodedFrame
    from app.inference.types import InferenceResult
    from app.sampling.scheduler import SampleDecision, SamplingScheduler
    from app.worker.binding_setup import PreparedBinding

LOG = logging.getLogger("streamfusion.worker.dispatch")


def confidence_floor(active: tuple[str, ...], bindings: dict[str, PreparedBinding]) -> float:
    lowest = min(float(bindings[bid].params.get("confidence", 0.5)) for bid in active)
    return max(0.05, lowest * 0.5)


class RunDispatch:
    """Serial result consumption keeps tracking, rules and evidence off the GPU thread."""

    def __init__(
        self,
        pool: ModelPool,
        run_id: str,
        bindings: dict[str, PreparedBinding],
        scheduler: SamplingScheduler,
        consume: Callable[[FrameRequest, InferenceResult], None],
        authorized: Callable[[], bool],
        windows: Callable[[], tuple[tuple[datetime, datetime], ...]],
        timeout: float,
    ) -> None:
        self.pool = pool
        self._run_id = run_id
        self._bindings = bindings
        self._scheduler = scheduler
        self._consume = consume
        self._authorized = authorized
        self._windows = windows
        self._timeout = max(0.5, timeout)
        self._generation = 0
        self._closing = Event()
        self.failed = Event()
        self._stats = RunMetrics(bindings)
        self._missed = dict.fromkeys(bindings, 0)
        self.pool.register(run_id, self._stats, windows)
        self._consumer = Thread(name=f"run-results-{run_id[:8]}", target=self._receive, daemon=True)
        self._consumer.start()

    def _allowed(self, generation: int, captured: datetime, deadline: float) -> bool:
        if (
            generation != self._generation
            or self._closing.is_set()
            or self.failed.is_set()
            or monotonic() >= deadline
            or not self._authorized()
        ):
            return False
        now = datetime.now(UTC)
        limit = self._scheduler.limit
        if limit is not None and not (limit.contains(captured) and limit.contains(now)):
            return False
        return any(a <= captured < b and a <= now < b for a, b in self._windows())

    def frame(self, session: str, windows: Sequence[tuple[datetime, datetime]]) -> None:
        self._stats.frame(session, windows, self._scheduler.limit)

    def submit(
        self,
        frame: DecodedFrame,
        decision: SampleDecision,
        raw: NDArray[np.uint8],
        rgb: NDArray[np.uint8],
    ) -> None:
        limit = self._scheduler.limit
        if limit is not None:
            limit.reserve(decision.due_bindings)
        for bid in decision.due_bindings:
            missed = self._scheduler.stats_for(bid).missed_samples
            self._stats.selected(bid, missed - self._missed[bid])
            self._missed[bid] = missed

        groups: dict[str, list[str]] = {}
        for bid in dict.fromkeys((*decision.due_bindings, *decision.track_due_bindings)):
            groups.setdefault(self._bindings[bid].model_key, []).append(bid)
        valid = partial(
            self._allowed, self._generation, frame.captured_at_utc, monotonic() + self._timeout
        )
        for key, active in groups.items():
            self.pool.submit(
                FrameRequest(
                    run_id=self._run_id,
                    key=key,
                    session_id=frame.source_session_id,
                    index=frame.frame_index,
                    pts=frame.pts_sec,
                    captured=frame.captured_at_utc,
                    raw=raw,
                    rgb=rgb,
                    confidence=confidence_floor(tuple(active), self._bindings),
                    due=tuple(b for b in decision.due_bindings if b in active),
                    tracking=tuple(b for b in decision.track_due_bindings if b in active),
                    valid=valid,
                    limit=limit,
                )
            )

    def _receive(self) -> None:
        while not self._closing.is_set():
            outcome = self.pool.take(self._run_id)
            if outcome is None:
                continue
            job, result = outcome
            success = False
            try:
                if (
                    not job.valid()
                    or result.frame_index != job.index
                    or f"{result.model_code}:{result.model_sha256}" != job.key
                ):
                    self._stats.dropped(job.due, expired=True)
                    continue
                self._consume(job, result)
                if not job.valid():
                    self._stats.dropped(job.due, expired=True)
                    continue
                success = result.status == "OK"
                for bid in job.due:
                    self._stats.completed(
                        bid,
                        utc_now_iso(job.captured),
                        success,
                        job.queue_ms,
                        job.inference_ms,
                    )
            except Exception as exc:
                LOG.error("Observation error runId=%s error=%s", self._run_id, type(exc).__name__)
                self.failed.set()
                for bid in job.due:
                    self._stats.completed(
                        bid,
                        utc_now_iso(job.captured),
                        False,
                        job.queue_ms,
                        job.inference_ms,
                    )
            finally:
                try:
                    if job.limit is not None:
                        job.limit.finish(job.due, success)
                finally:
                    self.pool.acknowledge(job)
                    del job, result, outcome

    def finish_session(self, *, cancel: bool) -> None:
        if cancel:
            self._generation += 1
        if not self.pool.drain(self._run_id, cancel=cancel, timeout=self._timeout):
            self.failed.set()
            raise TimeoutError("shared inference did not drain")
        self._generation += 1

    def close(self) -> None:
        try:
            self.finish_session(cancel=True)
        finally:
            self._closing.set()
            self._consumer.join(timeout=1.0)
