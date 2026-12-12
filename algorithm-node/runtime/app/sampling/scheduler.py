"""Media-time sampling scheduler with observation window enforcement."""

from __future__ import annotations

from collections.abc import Callable, Sequence
from dataclasses import dataclass
from datetime import datetime
from math import ceil

from app.sampling.frame_limit import FrameLimit, FramePlan, FrameProgress

_EPSILON = 1e-6


@dataclass(frozen=True)
class BindingSchedule:
    binding_id: str
    infer_fps: float
    track_fps: float | None = None

    @property
    def step_seconds(self) -> float:
        return 1.0 / self.infer_fps

    @property
    def track_step_seconds(self) -> float | None:
        if self.track_fps is None or float(self.track_fps) <= 0.0:
            return None
        return 1.0 / max(1e-4, float(self.track_fps))


@dataclass
class BindingSampleStats:
    expected_samples: int = 0
    actual_samples: int = 0
    missed_samples: int = 0
    outside_window_skips: int = 0
    last_observed_at: datetime | None = None
    next_due_pts: float = 0.0
    sample_index: int = 0
    next_track_due_pts: float = 0.0
    track_samples: int = 0


@dataclass(frozen=True)
class SampleDecision:
    due_bindings: tuple[str, ...]
    pts_sec: float
    captured_at_utc: datetime
    in_window: bool
    track_due_bindings: tuple[str, ...] = ()
    reset_observation: bool = False


def window_at(
    ts_utc: datetime, windows: Sequence[tuple[datetime, datetime]]
) -> tuple[datetime, datetime] | None:
    return next((pair for pair in windows if pair[0] <= ts_utc < pair[1]), None)


def _missed_in_windows(
    count: int,
    offset: float,
    step: float,
    captured: datetime,
    windows: Sequence[tuple[datetime, datetime]],
) -> int:
    """Count due points in a PTS gap without charging closed or overlapping windows twice."""
    missed = cursor = 0
    for start, end in sorted(windows):
        first = max(cursor, ceil(((start - captured).total_seconds() + offset - _EPSILON) / step))
        last = min(count, ceil(((end - captured).total_seconds() + offset - _EPSILON) / step))
        if last > first:
            missed += last - first
            cursor = last
    return missed


class SamplingScheduler:
    """Selects due bindings purely by presentation media time (pts_sec)."""

    def __init__(
        self,
        schedules: Sequence[BindingSchedule],
        plan: FramePlan | None = None,
        *,
        resume: FrameProgress | None = None,
        report: Callable[[FrameProgress], None] | None = None,
    ) -> None:
        self._plan = plan
        self._resume = resume
        self._report = report
        self._window_end: datetime | None = None
        self.grant: tuple[datetime, datetime] | None = None
        self.limit: FrameLimit | None = None
        self._schedules: dict[str, BindingSchedule] = {s.binding_id: s for s in schedules}
        self._stats: dict[str, BindingSampleStats] = {
            s.binding_id: BindingSampleStats() for s in schedules
        }
        self._session_id: str | None = None

    def reset_for_session(self, session_id: str) -> None:
        if self._session_id == session_id:
            return
        self._session_id = session_id
        for stats in self._stats.values():
            stats.next_due_pts = 0.0
            stats.sample_index = 0
            stats.next_track_due_pts = 0.0

    def stats_for(self, binding_id: str) -> BindingSampleStats:
        return self._stats[binding_id]

    def evaluate_frame(
        self,
        *,
        source_session_id: str,
        pts_sec: float,
        captured_at_utc: datetime,
        windows: Sequence[tuple[datetime, datetime]],
    ) -> SampleDecision:
        window = window_at(captured_at_utc, windows)
        allowed = window is not None
        # A decoder can skip the entire shutdown. Do not carry a hold across it.
        interrupted = (
            window is not None and self._window_end is not None and window[0] > self._window_end
        )
        self._window_end = window[1] if window is not None else None
        self.grant = window if self._plan is None else None
        new_cycle = False
        if self._plan is not None:
            if window is None:
                return SampleDecision((), pts_sec, captured_at_utc, False)
            if self.limit is None or not self.limit.contains(captured_at_utc):
                period = self._plan.cycle(captured_at_utc)
                if period is None or (self.limit is not None and period[0] <= self.limit.start):
                    return SampleDecision((), pts_sec, captured_at_utc, False)
                if self._resume is not None and period[0] < self._resume.trigger:
                    return SampleDecision((), pts_sec, captured_at_utc, False)
                self.limit = FrameLimit(
                    period,
                    self._plan.schedule.observeFrames,
                    self._schedules,
                    resume=self._resume,
                    report=self._report,
                )
                self._resume = None
                new_cycle = True
            # A completed quota ends inference but does not extend or shorten the original grant.
            self.grant = max(window[0], self.limit.start), min(window[1], self.limit.end)
            if self.limit.complete():
                return SampleDecision((), pts_sec, captured_at_utc, False)
        first = self._session_id != source_session_id
        self.reset_for_session(source_session_id)
        due: list[str] = []
        track_due: list[str] = []
        for binding_id, sched in self._schedules.items():
            stats = self._stats[binding_id]
            if self.limit is not None:
                if first or new_cycle:
                    stats.next_due_pts = stats.next_track_due_pts = pts_sec
                if not self.limit.available(binding_id):
                    continue
            step = sched.step_seconds
            if pts_sec + _EPSILON >= stats.next_due_pts:
                # Count any skipped sample slots accurately if frames jumped past multiple steps.
                slots_elapsed = int((pts_sec + _EPSILON - stats.next_due_pts) // step) + 1
                missed = 0
                if slots_elapsed > 1:
                    missed = _missed_in_windows(
                        slots_elapsed - 1,
                        pts_sec - stats.next_due_pts,
                        step,
                        captured_at_utc,
                        windows,
                    )
                expected = missed + int(allowed)
                stats.expected_samples += expected
                stats.missed_samples += missed
                stats.outside_window_skips += slots_elapsed - expected
                stats.next_due_pts += slots_elapsed * step
                stats.sample_index += slots_elapsed
                if allowed:
                    stats.actual_samples += 1
                    stats.last_observed_at = captured_at_utc
                    due.append(binding_id)

            track_step = sched.track_step_seconds
            if track_step is not None and pts_sec + _EPSILON >= stats.next_track_due_pts:
                track_slots = int((pts_sec + _EPSILON - stats.next_track_due_pts) // track_step) + 1
                stats.next_track_due_pts += track_slots * track_step
                if allowed:
                    stats.track_samples += 1
                    track_due.append(binding_id)
        return SampleDecision(
            due_bindings=tuple(due),
            pts_sec=pts_sec,
            captured_at_utc=captured_at_utc,
            in_window=allowed,
            track_due_bindings=tuple(track_due),
            reset_observation=new_cycle or interrupted,
        )
