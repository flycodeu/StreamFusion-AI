"""Media-time per-(binding, subject) event state machine with OPEN -> ACTIVE -> RESOLVED."""

from __future__ import annotations

from collections.abc import Callable
from dataclasses import dataclass, field
from datetime import datetime
from uuid import uuid4

from app.core.enums import JudgmentVerdict
from app.inference.types import Detection, DrawPrimitive
from app.scenes.base import SceneOutput, SubjectJudgment

_MAX_TIMERS = 4096


@dataclass(frozen=True)
class EvidencePolicy:
    save_raw_image: bool = False
    save_annotated_image: bool = False
    pre_record_seconds: int = 0
    post_record_seconds: int = 0
    recording_authorized: bool = False


@dataclass(frozen=True)
class TriggeredEvent:
    event_id: str
    assignment_id: str
    task_version: int
    run_id: str
    binding_id: str
    scenario_code: str
    subject_key: str
    observed_at_utc: datetime
    pts_sec: float
    frame_index: int
    source_session_id: str
    model_code: str
    model_sha256: str
    confidence: float
    reason_code: str
    overlays: tuple[DrawPrimitive, ...]
    evidence_policy: EvidencePolicy
    detections: tuple[Detection, ...] = ()
    result_kind: str = "ALARM"
    output: SceneOutput | None = None


@dataclass
class _SubjectTimer:
    violation_start_pts: float | None = None
    last_violation_pts: float | None = None
    last_pts_sec: float = -1.0
    cooldown_until_pts: float = -1.0
    pending_event_id: str | None = None
    active_event_id: str | None = None
    absent_since_pts: float | None = None
    observation_gaps: int = 0


@dataclass
class EventEngine:
    assignment_id: str
    task_version: int
    run_id: str
    _timers: dict[tuple[str, str], _SubjectTimer] = field(default_factory=dict)
    _untracked_cooldown_until: dict[str, float] = field(default_factory=dict)
    _untracked_pending: dict[str, str] = field(default_factory=dict)
    _session_id: str | None = None

    def interrupt_all(self) -> None:
        self._untracked_pending.clear()
        self._timers.clear()
        self._untracked_cooldown_until.clear()

    def active_timer_count(self) -> int:
        return len(self._timers)

    def _prune_timers(
        self,
        *,
        binding_id: str,
        pts_sec: float,
        retention_sec: float,
    ) -> None:
        expired: list[tuple[str, str]] = []
        for key, timer in self._timers.items():
            if key[0] != binding_id:
                continue
            if timer.active_event_id is not None or timer.violation_start_pts is not None:
                continue
            if (pts_sec - timer.last_pts_sec) < retention_sec:
                continue
            if timer.cooldown_until_pts > pts_sec + 1e-6:
                continue
            expired.append(key)
        for key in expired:
            self._timers.pop(key, None)

        if len(self._timers) > _MAX_TIMERS:
            by_age = sorted(self._timers.items(), key=lambda kv: kv[1].last_pts_sec)
            excess = len(self._timers) - _MAX_TIMERS
            for key, _timer in by_age[:excess]:
                self._timers.pop(key, None)

    def process(
        self,
        *,
        binding_id: str,
        scenario_code: str,
        source_session_id: str,
        frame_index: int,
        pts_sec: float,
        observed_at_utc: datetime,
        hold_seconds: float,
        cooldown_seconds: float,
        model_code: str,
        model_sha256: str,
        judgments: list[SubjectJudgment],
        evidence_policy: EvidencePolicy,
        max_gap_seconds: float | None = None,
        clear_seconds: float = 3.0,
        on_open: Callable[[TriggeredEvent], bool] | None = None,
    ) -> list[TriggeredEvent]:
        if self._session_id != source_session_id:
            self.interrupt_all()
            self._session_id = source_session_id

        triggered: list[TriggeredEvent] = []
        hold = max(0.0, float(hold_seconds))
        cooldown = max(0.0, float(cooldown_seconds))
        effective_gap = max(0.1, float(max_gap_seconds if max_gap_seconds is not None else 5.0))
        effective_clear = max(0.0, float(clear_seconds))

        # Global binding-level UNDETERMINED (e.g. inference timeout/error) breaks all streaks.
        if len(judgments) == 1 and judgments[0].subject_key == f"binding:{binding_id}":
            if judgments[0].verdict == JudgmentVerdict.UNDETERMINED:
                for (b_id, _s_key), timer in self._timers.items():
                    if b_id == binding_id:
                        timer.violation_start_pts = None
                        timer.observation_gaps += 1
            return triggered

        def open_event(event_id: str, judgment: SubjectJudgment) -> bool:
            recognition = judgment.verdict == JudgmentVerdict.RECOGNIZED
            if recognition and judgment.output is None:
                return False
            candidate = TriggeredEvent(
                event_id=event_id,
                assignment_id=self.assignment_id,
                task_version=self.task_version,
                run_id=self.run_id,
                binding_id=binding_id,
                scenario_code=scenario_code,
                subject_key=judgment.subject_key,
                observed_at_utc=observed_at_utc,
                pts_sec=pts_sec,
                frame_index=frame_index,
                source_session_id=source_session_id,
                model_code=model_code,
                model_sha256=model_sha256,
                confidence=judgment.confidence,
                reason_code=judgment.reason_code,
                overlays=judgment.overlays,
                detections=judgment.detections,
                evidence_policy=evidence_policy,
                result_kind="RECOGNITION" if recognition else "ALARM",
                output=judgment.output,
            )
            if on_open is not None and not on_open(candidate):
                return False
            triggered.append(candidate)
            return True

        seen_subjects: set[str] = set()
        for judgment in judgments:
            if not judgment.identity_stable:
                if judgment.verdict not in {JudgmentVerdict.VIOLATION, JudgmentVerdict.RECOGNIZED}:
                    continue
                # Unstable/untracked subjects must NEVER accumulate holdSeconds across frames.
                if hold > 1e-6:
                    continue
                if self._untracked_cooldown_until.get(binding_id, -1.0) > pts_sec + 1e-6:
                    continue
                event_id = self._untracked_pending.get(binding_id) or str(uuid4())
                if open_event(event_id, judgment):
                    self._untracked_pending.pop(binding_id, None)
                    self._untracked_cooldown_until[binding_id] = pts_sec + cooldown
                else:
                    self._untracked_pending[binding_id] = event_id
                continue

            seen_subjects.add(judgment.subject_key)
            key = (binding_id, judgment.subject_key)
            timer = self._timers.setdefault(key, _SubjectTimer())
            timer.last_pts_sec = pts_sec

            if judgment.verdict == JudgmentVerdict.UNDETERMINED:
                timer.violation_start_pts = None
                timer.observation_gaps += 1
                continue

            if judgment.verdict == JudgmentVerdict.COMPLIANT:
                timer.violation_start_pts = None
                if timer.active_event_id is not None:
                    if timer.absent_since_pts is None:
                        timer.absent_since_pts = pts_sec
                    if (pts_sec - timer.absent_since_pts) + 1e-6 >= effective_clear:
                        timer.active_event_id = None
                        timer.absent_since_pts = None
                        timer.last_violation_pts = None
                continue

            # Both recognized and alarm-producing subjects use the binding's hold and cooldown.
            timer.absent_since_pts = None
            if (
                timer.last_violation_pts is not None
                and (pts_sec - timer.last_violation_pts) > effective_gap + 1e-6
            ):
                # Observation gap exceeded: reset continuity so non-adjacent hits cannot combine.
                timer.violation_start_pts = None
                timer.active_event_id = None
                timer.observation_gaps += 1

            timer.last_violation_pts = pts_sec

            if timer.active_event_id is not None:
                # Episode stays ACTIVE while subject continuously violates; no duplicate alerts.
                continue

            if timer.violation_start_pts is None:
                timer.violation_start_pts = pts_sec

            elapsed = pts_sec - timer.violation_start_pts
            if elapsed + 1e-6 < hold:
                continue

            if timer.cooldown_until_pts > pts_sec + 1e-6:
                continue

            event_id = timer.pending_event_id or str(uuid4())
            if not open_event(event_id, judgment):
                timer.pending_event_id = event_id
                continue
            timer.pending_event_id = None
            timer.cooldown_until_pts = pts_sec + cooldown
            timer.violation_start_pts = None
            timer.active_event_id = event_id

        # Update absent subjects: preserve brief flicker within max_gap_seconds, resolve on clear.
        for (b_id, s_key), timer in list(self._timers.items()):
            if b_id == binding_id and s_key not in seen_subjects:
                if (
                    timer.last_violation_pts is not None
                    and (pts_sec - timer.last_violation_pts) > effective_gap + 1e-6
                ):
                    timer.violation_start_pts = None
                if timer.active_event_id is not None:
                    if timer.absent_since_pts is None:
                        timer.absent_since_pts = pts_sec
                    if (pts_sec - timer.absent_since_pts) + 1e-6 >= effective_clear:
                        timer.active_event_id = None
                        timer.absent_since_pts = None
                        timer.last_violation_pts = None

        self._prune_timers(
            binding_id=binding_id,
            pts_sec=pts_sec,
            retention_sec=max(effective_clear, effective_gap),
        )
        return triggered
