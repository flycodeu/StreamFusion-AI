"""Per-trigger business observation limits, independent of stream sessions and lease slices."""

from __future__ import annotations

from collections.abc import Callable, Iterable
from datetime import datetime, time, timedelta, timezone
from threading import Lock
from typing import Annotated, Any, Literal

from pydantic import AwareDatetime, BaseModel, Field

_SHANGHAI = timezone(timedelta(hours=8))


class FrameSchedule(BaseModel):
    mode: Literal["INTERVAL"]
    observeFrames: int = Field(strict=True, ge=1, le=10000)
    timeoutSeconds: int = Field(strict=True, ge=1, le=86400)
    intervalSeconds: int | None = Field(default=None, strict=True, ge=1, le=604800)
    times: list[time] = Field(default_factory=list, max_length=48)
    observeSeconds: None = None


class FramePlan(BaseModel):
    scheduleAnchor: AwareDatetime
    schedule: FrameSchedule

    @classmethod
    def from_spec(cls, spec: dict[str, Any]) -> FramePlan | None:
        raw = spec.get("schedule")
        if not isinstance(raw, dict) or raw.get("observeFrames") is None:
            return None
        plan = cls.model_validate(spec)
        s = plan.schedule
        if bool(s.intervalSeconds) == bool(s.times) or any(t.tzinfo for t in s.times):
            raise ValueError("frame schedule requires either an interval or local trigger times")
        return plan

    def cycle(self, captured: datetime) -> tuple[datetime, datetime] | None:
        """Windows authorize observation. The original trigger identifies its budget."""
        s = self.schedule
        anchor = self.scheduleAnchor
        if captured < anchor:
            return None
        if s.intervalSeconds:
            period = timedelta(seconds=s.intervalSeconds)
            start = anchor + (captured - anchor) // period * period
            next_start = start + period
        else:
            day = captured.astimezone(_SHANGHAI).date()
            triggers = sorted(datetime.combine(day, t, _SHANGHAI) for t in s.times)
            start = max(
                (t for t in triggers if t <= captured), default=triggers[-1] - timedelta(days=1)
            )
            next_start = next(
                (t for t in triggers if t > captured), triggers[0] + timedelta(days=1)
            )
        end = min(next_start, start + timedelta(seconds=s.timeoutSeconds))
        return (start, end) if start >= anchor and captured < end else None


class FrameProgress(BaseModel):
    """Absolute counts for one trigger. In-flight work never survives a worker exit."""

    trigger: AwareDatetime
    counts: dict[
        Annotated[str, Field(min_length=1, max_length=128)],
        Annotated[int, Field(strict=True, ge=0, le=10000)],
    ] = Field(min_length=1, max_length=32)

    def advances(self, previous: FrameProgress | None) -> bool:
        if previous is None:
            return True
        if self.counts.keys() != previous.counts.keys():
            return False
        if self.trigger != previous.trigger:
            return self.trigger > previous.trigger
        return all(self.counts[key] >= n for key, n in previous.counts.items())


class FrameLimit:
    """One bounded counter per binding. Pending work occupies a slot until its outcome."""

    def __init__(
        self,
        period: tuple[datetime, datetime],
        target: int,
        bindings: Iterable[str],
        *,
        resume: FrameProgress | None = None,
        report: Callable[[FrameProgress], None] | None = None,
    ) -> None:
        self.start, self.end = period
        self.target = target
        self._lock = Lock()
        self._remaining = dict.fromkeys(bindings, target)
        self._pending = dict.fromkeys(self._remaining, 0)
        self._report = report
        if resume is not None and resume.trigger == self.start:
            if (
                resume.counts.keys() != self._remaining.keys()
                or max(resume.counts.values()) > target
            ):
                raise ValueError("frame checkpoint does not match this run")
            self._remaining = {key: target - n for key, n in resume.counts.items()}

    def contains(self, when: datetime) -> bool:
        return self.start <= when < self.end

    def complete(self, binding: str | None = None) -> bool:
        with self._lock:
            if binding is not None:
                return self._remaining[binding] == 0
            return not any(self._remaining.values())

    def available(self, binding: str) -> bool:
        with self._lock:
            return self._remaining[binding] > self._pending[binding]

    def completed_count(self, binding: str) -> int:
        with self._lock:
            return self.target - self._remaining[binding]

    def reserve(self, due: tuple[str, ...]) -> None:
        # The decoder is the sole producer. A completion can only free a pending slot.
        with self._lock:
            for key in due:
                self._pending[key] += 1

    def observed(self, binding: str) -> None:
        """A synchronous worker has no pending queue."""
        self._complete((binding,), success=True, queued=False)

    def finish(self, due: tuple[str, ...], success: bool) -> None:
        self._complete(due, success=success, queued=True)

    def _complete(self, due: tuple[str, ...], *, success: bool, queued: bool) -> None:
        if not due:
            return
        with self._lock:
            for key in due:
                if queued:
                    self._pending[key] -= 1
                if success:
                    self._remaining[key] -= 1
            if not success or self._report is None:
                return
            counts = {key: self.target - n for key, n in self._remaining.items()}
        # Never block the decoder or model pool on the worker control pipe.
        self._report(FrameProgress(trigger=self.start, counts=counts))
