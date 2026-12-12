"""Exercise frame budgets through the real sampler and both worker execution paths."""

from __future__ import annotations

import threading
from collections.abc import Iterator
from dataclasses import replace
from datetime import UTC, datetime, timedelta
from pathlib import Path
from typing import Any
from unittest.mock import Mock

import pytest

from app.decoding.decoder import DecodedFrame
from app.inference.types import BoundingBox, Detection, InferenceResult
from app.sampling.frame_limit import FramePlan
from app.sampling.scheduler import BindingSchedule, SampleDecision, SamplingScheduler
from app.worker.model_pool import ModelPool
from app.worker.pipeline import run_media_pipeline
from app.worker.shared_dispatch import RunDispatch
from app.worker.spec_models import ScenarioBindingSpec
from tests.test_shared_inference import DIGEST, KEY, RGB, Detector, _binding, _install


def spec(anchor: datetime, **overrides: Any) -> dict[str, Any]:
    return {
        "scheduleAnchor": anchor.isoformat(),
        "schedule": {
            "mode": "INTERVAL",
            "observeFrames": 2,
            "timeoutSeconds": 15,
            "intervalSeconds": 10,
            **overrides,
        },
    }


@pytest.mark.parametrize("interval", [93, 300, 600, 20000, 86400])
def test_configured_interval_is_not_clamped_or_rounded(interval: int) -> None:
    binding = ScenarioBindingSpec(inferFps=1 / interval)
    schedule = BindingSchedule("slow", binding.inferFps)
    assert schedule.step_seconds == pytest.approx(interval, abs=1e-9)


def test_cycles_survive_renewal_and_new_pts_but_reset_even_in_a_merged_window() -> None:
    start = datetime(2026, 12, 12, tzinfo=UTC)
    scheduler = SamplingScheduler(
        [BindingSchedule("fast", 1, 1), BindingSchedule("slow", 0.2, 0)],
        FramePlan.from_spec(spec(start)),
    )

    def tick(second: int, session: str = "A", *, allowed: bool = True) -> SampleDecision:
        captured = start + timedelta(seconds=second)
        return scheduler.evaluate_frame(
            source_session_id=session,
            pts_sec=second + 20 if session == "A" else second - 6,
            captured_at_utc=captured,
            windows=[(captured, captured + timedelta(seconds=45))] if allowed else [],
        )

    assert not tick(0, allowed=False).in_window
    assert tick(1).due_bindings == ("fast", "slow")
    limit = scheduler.limit
    assert limit is not None
    limit.observed("fast")
    limit.observed("slow")
    assert tick(2).due_bindings == ("fast",)
    limit.observed("fast")
    assert tick(3).track_due_bindings == ()
    assert tick(6, "B").due_bindings == ("slow",)
    assert scheduler.limit is limit
    limit.observed("slow")
    assert not tick(7, "B").in_window
    assert tick(10, "B").due_bindings == ("fast", "slow")
    assert scheduler.limit is not limit
    assert scheduler.limit is not None and scheduler.limit.completed_count("fast") == 0
    assert not tick(9, "B").in_window  # late frame cannot reopen the previous budget


def test_clock_triggers_and_timeout_are_left_closed_right_open() -> None:
    # Midnight in Shanghai. The previous trigger was yesterday at 23:59.
    midnight = datetime(2026, 12, 11, 16, tzinfo=UTC)
    minute = timedelta(minutes=1)
    plan = FramePlan.from_spec(
        spec(
            midnight - 2 * minute,
            intervalSeconds=None,
            times=["00:01", "23:59:00"],
            timeoutSeconds=180,
        )
    )
    assert plan is not None
    assert plan.cycle(midnight) == (midnight - minute, midnight + minute)
    assert plan.cycle(midnight + minute) == (midnight + minute, midnight + 4 * minute)
    assert plan.cycle(midnight + 4 * minute) is None
    assert plan.cycle(midnight - 3 * minute) is None


@pytest.mark.parametrize(
    "invalid",
    [
        {"observeFrames": True},
        {"observeFrames": 0},
        {"observeFrames": 10001},
        {"observeSeconds": 3},
        {"intervalSeconds": None},
        {"times": ["01:00"]},
        {"timeoutSeconds": 0},
        {"mode": "CONTINUOUS"},
    ],
)
def test_invalid_frame_schedules_do_not_fall_back_to_timed_observation(
    invalid: dict[str, Any],
) -> None:
    with pytest.raises(ValueError):
        FramePlan.from_spec(spec(datetime.now(UTC), **invalid))


@pytest.mark.parametrize("shared", [False, True])
def test_failed_and_track_only_frames_do_not_spend_the_limit(
    tmp_path: Path, monkeypatch: pytest.MonkeyPatch, shared: bool
) -> None:
    _install(tmp_path)
    pool = ModelPool() if shared else None

    class FailOnce(Detector):
        def detect(self, *args: Any, **kwargs: Any) -> InferenceResult:
            result = super().detect(*args, **kwargs)
            return replace(result, status="TIMEOUT") if result.frame_index == 0 else result

    detector = FailOnce()
    anchor = datetime.now(UTC) - timedelta(seconds=1)

    class Source:
        def __init__(self, url: str) -> None:
            pass

        def open_session(self) -> Iterator[DecodedFrame]:
            for i in range(16):
                yield DecodedFrame.from_rgb(
                    source_session_id="live",
                    frame_index=i,
                    pts_sec=i / 2,
                    captured_at_utc=datetime.now(UTC),
                    rgb=RGB,
                )
                if pool is not None:
                    assert pool.drain("test", cancel=False, timeout=2)

        def close(self) -> None:
            pass

    monkeypatch.setattr(
        "app.inference.backends.onnx.OnnxDetectorBackend", lambda *a, **kw: detector
    )
    monkeypatch.setattr("app.sources.media.PyAvMediaSource", Source)
    events: list[dict[str, Any]] = []
    task = spec(anchor)
    task["scenarios"] = [
        {"taskScenarioId": bid, "scenarioCode": "fire_detect", "trackFps": 2, "inferFps": fps}
        for bid, fps in (("fast", 1), ("slow", 0.5))
    ]
    try:
        rc = run_media_pipeline(
            {
                "runId": "test",
                "assignmentId": "local-1",
                "taskVersion": 1,
                "streamUrl": "test.mp4",
                "runtimeConfig": {
                    "modelsDir": str(tmp_path),
                    "stagingDir": str(tmp_path / "stage"),
                    "pinnedModels": {"fire": DIGEST},
                },
            },
            task,
            threading.Event(),
            threading.Lock(),
            [(anchor, anchor + timedelta(seconds=45))],
            1.0,
            emit_fn=events.append,
            model_pool=pool,
        )
        assert rc == 0
        # Failed at t=0. Fast succeeds at 1s/2s and slow at 2s/4s. Tracking then stops too.
        assert detector.indices == list(range(9))
        if shared:
            rows = events[-1]["models"][0]["bindings"]
            assert len(rows) == 2
            for row in rows:
                assert row["observed"] == 2 and row["failures"] == 1
                assert row["frameObserved"] == row["frameTarget"] == 2
                assert not row["inWindow"]
    finally:
        if pool is not None:
            pool.close()


@pytest.mark.parametrize("paused", [False, True])
def test_pause_between_decoded_frames_breaks_hold_but_preserves_budget(
    tmp_path: Path, monkeypatch: pytest.MonkeyPatch, paused: bool
) -> None:
    _install(tmp_path)
    anchor = datetime(2026, 12, 12, tzinfo=UTC)
    second = timedelta(seconds=1)
    end = anchor + 10 * second
    windows = [(anchor, anchor + second), (anchor + 2 * second, end)] if paused else [(anchor, end)]
    clock, source, packager = Mock(), Mock(), Mock()

    def frames() -> Iterator[DecodedFrame]:
        # No decoded frame falls inside the shutdown [1, 2).
        for t in (0, 2, 4):
            clock.now.return_value = anchor + t * second
            yield DecodedFrame.from_rgb(
                source_session_id="live",
                frame_index=t,
                pts_sec=t,
                captured_at_utc=clock.now(),
                rgb=RGB,
            )

    class Fire(Detector):
        def detect(self, *args: Any, **kwargs: Any) -> InferenceResult:
            hit = Detection(0, "fire", 0.9, BoundingBox(1, 1, 27, 27), "fire", DIGEST)
            return replace(super().detect(*args, **kwargs), detections=(hit,))

    detector = Fire()
    source.open_session.side_effect = frames
    monkeypatch.setattr("app.sources.media.PyAvMediaSource", Mock(return_value=source))
    monkeypatch.setattr("app.worker.pipeline.datetime", clock)
    monkeypatch.setattr(
        "app.inference.backends.onnx.OnnxDetectorBackend", Mock(return_value=detector)
    )
    monkeypatch.setattr("app.evidence.packager.EvidencePackager", Mock(return_value=packager))
    task = spec(anchor)
    task["scenarios"] = [
        {
            "scenarioCode": "fire_detect",
            "inferFps": 0.5,
            "trackFps": 0,
            "params": {"holdSeconds": 2},
        }
    ]
    rc = run_media_pipeline(
        {
            "runId": "test",
            "assignmentId": "local-1",
            "taskVersion": 1,
            "streamUrl": "test.mp4",
            "runtimeConfig": {"modelsDir": str(tmp_path), "stagingDir": str(tmp_path / "stage")},
        },
        task,
        threading.Event(),
        threading.Lock(),
        windows,
        1.0,
        emit_fn=Mock(),
    )
    assert rc == 0
    assert detector.indices == [0, 2]
    assert packager.stage_event.call_count == (0 if paused else 1)


def test_queued_work_cannot_overshoot_and_expired_work_releases_its_slot() -> None:
    anchor = datetime.now(UTC) - timedelta(seconds=1)
    windows = [(anchor, anchor + timedelta(seconds=45))]
    scheduler = SamplingScheduler([BindingSchedule("fire", 1)], FramePlan.from_spec(spec(anchor)))
    backend = Detector()
    pool = ModelPool()
    pool.acquire("run", KEY, ("signature",), lambda: backend)
    consumed: list[int] = []
    dispatch = RunDispatch(
        pool,
        "run",
        {"fire": _binding()},
        scheduler,
        lambda job, result: consumed.append(job.index),
        lambda: True,
        lambda: tuple(windows),
        3.0,
    )

    def submit(index: int) -> None:
        frame = DecodedFrame.from_rgb(
            source_session_id="source",
            frame_index=index,
            pts_sec=index,
            captured_at_utc=datetime.now(UTC),
            rgb=RGB,
        )
        choice = scheduler.evaluate_frame(
            source_session_id="source",
            pts_sec=index,
            captured_at_utc=frame.captured_at_utc,
            windows=windows,
        )
        dispatch.frame("source", windows)
        if choice.due_bindings:
            dispatch.submit(frame, choice, RGB, RGB)

    try:
        backend.block.clear()
        submit(0)
        assert backend.started.wait(2)
        submit(1)
        submit(2)
        windows.clear()
        backend.block.set()
        assert pool.drain("run", cancel=False, timeout=2)
        assert not consumed
        windows.append((anchor, anchor + timedelta(seconds=45)))
        for i in range(3, 12):
            submit(i)
            assert pool.drain("run", cancel=False, timeout=2)
        assert consumed == [3, 4]
        assert backend.indices == [0, 3, 4]
        assert scheduler.limit is not None and scheduler.limit.complete()
    finally:
        backend.block.set()
        dispatch.close()
        pool.release("run")
        pool.close()
