"""Media-time sampling scheduler with observation window enforcement."""

from __future__ import annotations

from collections.abc import Sequence
from dataclasses import dataclass
from datetime import datetime

from app.worker.protocol import ObservationWindow

_EPSILON = 1e-6


@dataclass(frozen=True)
class BindingSchedule:
    binding_id: str
    infer_fps: float
    track_fps: float | None = None

    @property
    def step_seconds(self) -> float:
        fps = max(1e-4, float(self.infer_fps))
        return 1.0 / fps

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


def parse_windows(windows: Sequence[ObservationWindow]) -> list[tuple[datetime, datetime]]:
    parsed: list[tuple[datetime, datetime]] = []
    for window in windows:
        start = datetime.fromisoformat(window.start.replace("Z", "+00:00"))
        end = datetime.fromisoformat(window.end.replace("Z", "+00:00"))
        parsed.append((start, end))
    return parsed


def is_in_windows(ts_utc: datetime, parsed_windows: Sequence[tuple[datetime, datetime]]) -> bool:
    if not parsed_windows:
        return False
    return any(start <= ts_utc < end for start, end in parsed_windows)


class SamplingScheduler:
    """Selects due bindings purely by presentation media time (pts_sec)."""

    def __init__(self, schedules: Sequence[BindingSchedule]) -> None:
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
        self.reset_for_session(source_session_id)
        allowed = is_in_windows(captured_at_utc, windows)
        due: list[str] = []
        track_due: list[str] = []
        for binding_id, sched in self._schedules.items():
            stats = self._stats[binding_id]
            step = sched.step_seconds
            if pts_sec + _EPSILON >= stats.next_due_pts:
                # Count any skipped sample slots accurately if frames jumped past multiple steps.
                slots_elapsed = int((pts_sec + _EPSILON - stats.next_due_pts) // step) + 1
                stats.expected_samples += slots_elapsed
                if slots_elapsed > 1 and allowed:
                    stats.missed_samples += slots_elapsed - 1
                stats.next_due_pts += slots_elapsed * step
                stats.sample_index += slots_elapsed
                if not allowed:
                    stats.outside_window_skips += slots_elapsed
                else:
                    stats.actual_samples += 1
                    stats.last_observed_at = captured_at_utc
                    due.append(binding_id)

            track_step = sched.track_step_seconds
            if track_step is not None and pts_sec + _EPSILON >= stats.next_track_due_pts:
                track_slots = (
                    int((pts_sec + _EPSILON - stats.next_track_due_pts) // track_step) + 1
                )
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
        )
