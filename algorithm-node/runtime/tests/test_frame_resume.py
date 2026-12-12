"""Replay a real frame budget through the supervisor and the next worker's bootstrap."""

from datetime import UTC, datetime, timedelta
from pathlib import Path
from unittest.mock import Mock

from app.core.enums import RunState
from app.sampling.frame_limit import FramePlan, FrameProgress
from app.sampling.scheduler import BindingSchedule, SampleDecision, SamplingScheduler
from app.worker.event_codec import apply_worker_event
from app.worker.model_pool import FrameRequest
from app.worker.process_io import ManagedRun, bootstrap_payload
from app.worker.spec_models import parse_task_spec
from tests.test_frame_limit import spec
from tests.test_shared_inference import RGB
from tests.test_shared_worker import _request, _settings

START = datetime(2020, 1, 1, tzinfo=UTC)
WINDOWS = [(START, START + timedelta(seconds=45))]


def _entry() -> ManagedRun:
    request = _request(1)
    request.spec.update(spec(START))
    # A historical second binding has no explicit ID.
    request.spec["scenarios"].append({"scenarioCode": "smoke_detect"})
    return ManagedRun(
        request,
        str(request.runId),
        None,
        [],
        RunState.RUNNING,
        "OBSERVING",
        START.isoformat(),
        START.isoformat(),
    )


def _send(entry: ManagedRun, raw: object) -> None:
    apply_worker_event(
        entry,
        {"type": "frame_progress", "progress": raw},
        on_event_delivery=lambda _: None,
    )


def _worker(entry: ManagedRun, tmp_path: Path) -> SamplingScheduler:
    payload = bootstrap_payload(entry, _settings(tmp_path))
    saved = payload["frameProgress"]
    scenes = parse_task_spec(payload["spec"]).scenarios
    return SamplingScheduler(
        [BindingSchedule(scene.binding_id(i), 1, 2) for i, scene in enumerate(scenes, 1)],
        FramePlan.from_spec(payload["spec"]),
        resume=FrameProgress.model_validate(saved) if saved else None,
        report=lambda progress: _send(entry, progress.model_dump(mode="json")),
    )


def _tick(worker: SamplingScheduler, second: float) -> SampleDecision:
    return worker.evaluate_frame(
        source_session_id="camera",
        pts_sec=second,
        captured_at_utc=START + timedelta(seconds=second),
        windows=WINDOWS,
    )


def test_restart_restores_only_completed_business_observations(tmp_path: Path) -> None:
    entry = _entry()
    first = _worker(entry, tmp_path)
    due = _tick(first, 0).due_bindings
    assert due == ("b1", "bind-02")
    limit = first.limit
    assert limit is not None
    limit.reserve(due)
    limit.finish(("b1",), success=False)
    expired = FrameRequest(
        entry.run_id,
        "model",
        "camera",
        0,
        0,
        START,
        RGB,
        RGB,
        0.5,
        ("bind-02",),
        (),
        lambda: False,
        limit=limit,
    )
    expired.discard(Mock(), expired=True)
    assert bootstrap_payload(entry, _settings(tmp_path))["frameProgress"] is None

    assert _tick(first, 1).due_bindings == due
    limit.reserve(due)
    limit.finish(due, success=True)
    tracking = _tick(first, 1.5)
    assert not tracking.due_bindings and tracking.track_due_bindings == due
    assert _tick(first, 2).due_bindings == due
    limit.reserve(due)
    limit.finish(("b1",), success=True)
    # The second binding still has an in-flight observation at worker exit.
    assert not _tick(first, 3).due_bindings
    assert entry.frame_progress is not None
    assert entry.frame_progress.counts == {"b1": 2, "bind-02": 1}

    resumed = _worker(entry, tmp_path)
    assert _tick(resumed, 4).due_bindings == ("bind-02",)
    assert resumed.limit is not None
    resumed.limit.observed("bind-02")
    assert resumed.limit.complete()

    completed = _worker(entry, tmp_path)
    idle = _tick(completed, 5)
    assert not idle.in_window and not idle.due_bindings and not idle.track_due_bindings
    assert _tick(completed, 10).due_bindings == due
    assert completed.limit is not None and completed.limit.completed_count("b1") == 0
    completed.limit.observed("b1")
    assert entry.frame_progress.counts == {"b1": 1, "bind-02": 0}
    restarted = _worker(entry, tmp_path)
    assert not _tick(restarted, 9).in_window
    assert _tick(restarted, 11).due_bindings == due


def test_invalid_or_delayed_progress_cannot_poison_the_next_bootstrap(tmp_path: Path) -> None:
    entry = _entry()
    current = START + timedelta(seconds=10)
    counts = {"b1": 2, "bind-02": 1}
    valid = {"trigger": current.isoformat(), "counts": counts}
    future = datetime.now(UTC).replace(microsecond=0) + timedelta(days=1)
    future -= timedelta(seconds=future.second % 10)
    invalid = [
        None,
        {**valid, "counts": {"other": 1}},
        {**valid, "counts": {**counts, "b1": True}},
        {**valid, "counts": {**counts, "b1": 3}},
        {**valid, "trigger": "not-a-time"},
        {**valid, "trigger": (current + timedelta(seconds=1)).isoformat()},
        {**valid, "trigger": future.isoformat()},
    ]
    for malformed in invalid:
        _send(entry, malformed)
    assert entry.frame_progress is None
    _send(entry, valid)
    _send(entry, {**valid, "counts": {"b1": 1, "bind-02": 2}})
    _send(entry, {**valid, "trigger": START.isoformat()})
    for malformed in invalid:
        _send(entry, malformed)
    assert entry.frame_progress == FrameProgress(trigger=current, counts=counts)
    assert _tick(_worker(entry, tmp_path), 12).due_bindings == ("bind-02",)
