"""P6-02: exercise the actual worker pipeline, replacing only ONNX and media I/O."""

from __future__ import annotations

import hashlib
import json
import threading
from collections.abc import Iterator
from concurrent.futures import ThreadPoolExecutor
from datetime import UTC, datetime, timedelta
from pathlib import Path
from typing import Any

import numpy as np
import pytest

from app.decoding.decoder import DecodedFrame
from app.events.engine import EvidencePolicy
from app.inference.types import InferenceResult, WarmupInfo
from app.sampling.scheduler import BindingSchedule, SamplingScheduler
from app.worker.binding_setup import PreparedBinding
from app.worker.inference_metrics import RunMetrics
from app.worker.model_pool import FrameRequest, ModelPool
from app.worker.pipeline import run_media_pipeline
from app.worker.runner import _Run
from app.worker.shared_dispatch import RunDispatch

DIGEST = hashlib.sha256(b"fake").hexdigest()
KEY = f"fire:{DIGEST}"
RGB = np.zeros((32, 32, 3), dtype=np.uint8)


class Detector:
    model_code = "fire"
    model_sha256 = DIGEST

    def __init__(self) -> None:
        self.load_count = 0
        self.warm_count = 0
        self.close_count = 0
        self.indices: list[int] = []
        self.block = threading.Event()
        self.block.set()
        self.started = threading.Event()

    def load(self) -> None:
        self.load_count += 1

    def warmup(self) -> WarmupInfo:
        self.warm_count += 1
        return WarmupInfo("onnxruntime", "CPUExecutionProvider", "cpu", 0, (1, 3, 32, 32))

    def detect(self, frame_rgb: Any, *, frame_index: int, conf_threshold: float) -> InferenceResult:
        self.started.set()
        assert self.block.wait(timeout=3)
        self.indices.append(frame_index)
        return InferenceResult(
            "OK", self.model_code, self.model_sha256, "onnx", "cpu", frame_index, 1.0
        )

    def close(self) -> None:
        self.close_count += 1


def _binding() -> PreparedBinding:
    return PreparedBinding(
        "fire", "fire_detect", KEY, 1.0, 5.0, {}, "CENTER", None, [], EvidencePolicy()
    )


def _windows() -> tuple[tuple[datetime, datetime], ...]:
    now = datetime.now(UTC)
    return ((now - timedelta(minutes=2), now + timedelta(minutes=2)),)


@pytest.fixture
def pool() -> Iterator[ModelPool]:
    worker = ModelPool()
    try:
        yield worker
    finally:
        worker.close()


def _install(tmp_path: Path) -> None:
    (tmp_path / "model.onnx").write_bytes(b"fake")
    (tmp_path / "manifest.json").write_text(
        json.dumps(
            {
                "modelCode": "fire",
                "name": "fire",
                "labels": {"0": "fire"},
                "scenarios": ["fire_detect"],
                "artifactPath": "model.onnx",
            }
        ),
        encoding="utf-8",
    )


def _run(
    run: str, tmp_path: Path, pool: ModelPool, events: list[dict[str, Any]], *, pin: bool = True
) -> int:
    return run_media_pipeline(
        {
            "runId": run,
            "assignmentId": "local-1",
            "taskVersion": 1,
            "streamUrl": "test.mp4",
            "runtimeConfig": {
                "modelsDir": str(tmp_path),
                "stagingDir": str(tmp_path / run),
                "pinnedModels": {"fire": DIGEST} if pin else {},
            },
        },
        {
            "scenarios": [
                {
                    "taskScenarioId": f"b-{k}",
                    "scenarioCode": "fire_detect",
                    "trackFps": 0,
                    "params": {"confidence": 0.4 + k * 0.2},
                }
                for k in range(2)
            ]
        },
        threading.Event(),
        threading.Lock(),
        list(_windows()),
        1.0,
        emit_fn=events.append,
        model_pool=pool,
    )


def test_five_runs_share_one_load_and_duplicate_bindings_one_call(
    tmp_path: Path, monkeypatch: pytest.MonkeyPatch, pool: ModelPool
) -> None:
    _install(tmp_path)
    backend = Detector()
    barrier = threading.Barrier(5, timeout=5)

    class Source:
        def __init__(self, url: str) -> None:
            pass

        def open_session(self) -> Iterator[DecodedFrame]:
            barrier.wait()
            yield DecodedFrame.from_rgb(
                source_session_id="camera",
                frame_index=0,
                pts_sec=0,
                captured_at_utc=datetime.now(UTC),
                rgb=RGB,
            )

        def close(self) -> None:
            pass

    monkeypatch.setattr("app.inference.backends.onnx.OnnxDetectorBackend", lambda *a, **k: backend)
    monkeypatch.setattr("app.sources.media.PyAvMediaSource", Source)
    samples: list[list[dict[str, Any]]] = [[] for _ in range(5)]
    with ThreadPoolExecutor(max_workers=5) as executor:
        futures = [executor.submit(_run, str(i), tmp_path, pool, samples[i]) for i in range(5)]
        assert [job.result(timeout=8) for job in futures] == [0] * 5
    assert backend.load_count == backend.warm_count == backend.close_count == 1
    assert backend.indices == [0] * 5
    for events in samples:
        assert any(e.get("lastResultAt") for e in events)
        model = events[-1]["models"][0]
        assert model["loadCount"] == 1
        assert len(model["bindings"]) == 2
        for row in model["bindings"]:
            assert row["observed"] == row["expected"] == 1
            assert row["lastObservedAt"] is not None
            assert row["queueP95Ms"] >= 0 and row["inferenceP95Ms"] >= 0


def test_rejects_changed_model_before_loading(tmp_path: Path, pool: ModelPool) -> None:
    _install(tmp_path)
    events: list[dict[str, Any]] = []
    assert _run("a", tmp_path, pool, events, pin=False) == 2
    assert events[-1]["reasonCode"] == "MODEL_MISSING"


def _job(run: str, index: int, *, tracking_only: bool = False) -> FrameRequest:
    return FrameRequest(
        run,
        KEY,
        run,
        index,
        float(index),
        datetime.now(UTC),
        RGB,
        RGB,
        0.25,
        () if tracking_only else ("fire",),
        ("fire",),
        lambda: True,
    )


def _take(pool: ModelPool, run: str) -> int:
    for _ in range(10):
        item = pool.take(run)
        if item:
            job, result = item
            pool.acknowledge(job)
            assert result.status == "OK"
            return result.frame_index
    raise AssertionError("timed out waiting for detection")


def test_same_rate_bursts_rotate_even_if_earlier_arrivals_keep_refilling(pool: ModelPool) -> None:
    detector = Detector()
    for run in "abc":
        pool.acquire(run, KEY, ("same",), lambda: detector)
        pool.register(run, RunMetrics({"fire": _binding()}), _windows)
    for index, run in enumerate("ab"):
        pool.submit(_job(run, index))
        assert _take(pool, run) == index
    detector.block.clear()
    detector.started.clear()
    pool.submit(_job("c", 2))
    assert detector.started.wait(2)
    # B arrives before A this time, but A has waited longest since its last turn.
    pool.submit(_job("b", 4))
    pool.submit(_job("a", 3))
    detector.block.set()
    assert [_take(pool, run) for run in "cab"] == [2, 3, 4]
    assert detector.indices == [0, 1, 2, 3, 4]
    for run in "abc":
        pool.release(run)


def test_one_waiting_position_per_run_preserves_order_and_low_frequency_demand(
    pool: ModelPool,
) -> None:
    detector = Detector()
    detector.block.clear()
    for run in "abc":
        pool.acquire(run, KEY, ("same",), lambda: detector)
        pool.register(run, RunMetrics({"fire": _binding()}), _windows)
    pool.submit(_job("a", 10))
    assert detector.started.wait(2)
    pool.submit(_job("b", 20))
    pool.submit(_job("c", 30))
    pool.submit(_job("b", 21))  # latest frame, same position
    pool.submit(_job("c", 31, tracking_only=True))  # keep business observation 30
    pool.submit(_job("a", 11))
    sample = pool.metrics_for("b")
    assert sample is not None
    model = sample["models"][0]
    assert (model["waiting"], model["inFlight"]) == (3, 1)
    assert model["bindings"][0]["replaced"] == 1
    detector.block.set()
    assert [_take(pool, run) for run in "abca"] == [10, 21, 30, 11]
    assert detector.indices == [10, 21, 30, 11]
    pool.release("b")
    pool.release("c")
    closes_before_last_release = detector.close_count
    pool.release("a")
    assert (closes_before_last_release, detector.close_count) == (0, 1)


@pytest.mark.parametrize(
    ("previous_end", "renewal", "accepted"),
    [
        (10, (-1, 44), True),  # rolling 45-second grant
        (10, (-1, 10), False),  # same end, later start
        (10, (-1, 5), False),  # shortened
        (10, (5, 50), False),  # future, overlaps old grant
        (10, (15, 60), False),  # disjoint
        (-1, (-2, 43), False),  # overlapping but the old grant already ended
        (10, None, False),  # revoked
    ],
)
def test_window_refresh_during_another_runs_inference(
    pool: ModelPool,
    monkeypatch: pytest.MonkeyPatch,
    previous_end: int,
    renewal: tuple[int, int] | None,
    accepted: bool,
) -> None:
    now = datetime.now(UTC)

    def at(seconds: int) -> datetime:
        return now + timedelta(seconds=seconds)

    def window(start: int, end: int) -> dict[str, str]:
        return {"start": at(start).isoformat(), "end": at(end).isoformat()}

    run = _Run(
        {
            "protocol": 1,
            "sessionId": "session-b",
            "runId": "b",
            "generation": "g",
            "spec": {"scenarios": [{"scenarioCode": "fire_detect"}]},
            "windows": [window(-70, -36), window(-35, previous_end)],
        }
    )
    acks: list[dict[str, Any]] = []
    monkeypatch.setattr(run, "emit", acks.append)
    detector = Detector()
    detector.block.clear()
    for owner in ("a", "b"):
        pool.acquire(owner, KEY, ("same",), lambda: detector)
    pool.register("a", RunMetrics({"fire": _binding()}), _windows)
    scheduler = SamplingScheduler([BindingSchedule("fire", 1.0)])
    returned: list[int] = []
    dispatch = RunDispatch(
        pool,
        "b",
        {"fire": _binding()},
        scheduler,
        lambda _, result: returned.append(result.frame_index),
        run.authorized,
        lambda: tuple(run.windows),
        3.0,
    )
    try:
        pool.submit(_job("a", 10))
        assert detector.started.wait(2)
        frame = DecodedFrame.from_rgb(
            source_session_id="b", frame_index=20, pts_sec=0, captured_at_utc=at(-3), rgb=RGB
        )
        decision = scheduler.evaluate_frame(
            source_session_id="b", pts_sec=0, captured_at_utc=at(-3), windows=run.windows
        )
        dispatch.submit(frame, decision, RGB, RGB)
        run.control(
            {
                "type": "windows",
                "requestId": "refresh",
                "windows": [window(*renewal)] if renewal else [],
            }
        )
        assert acks == [{"type": "windows_applied", "requestId": "refresh"}]
        if renewal:
            start, end = renewal
            assert run.windows == [(at(-35 if accepted else start), at(end))]
        else:
            assert not run.windows
        detector.block.set()
        assert _take(pool, "a") == 10
        assert pool.drain("b", cancel=False, timeout=2)
        metrics = pool.metrics_for("b")
        assert metrics is not None
        row = metrics["models"][0]["bindings"][0]
        assert (row["observed"], row["expired"]) == (int(accepted), int(not accepted))
        assert returned == ([20] if accepted else [])
        assert detector.indices == ([10, 20] if accepted else [10])
    finally:
        detector.block.set()
        dispatch.close()
        pool.release("b")
        pool.release("a")


def test_lease_expires_during_detect_result_discarded_and_reference_drained(
    pool: ModelPool,
) -> None:
    detector = Detector()
    detector.block.clear()
    pool.acquire("a", KEY, ("same",), lambda: detector)
    scheduler = SamplingScheduler([BindingSchedule("fire", 1.0, 5.0)])
    allowed = threading.Event()
    allowed.set()
    returned: list[InferenceResult] = []
    dispatch = RunDispatch(
        pool,
        "a",
        {"fire": _binding()},
        scheduler,
        lambda _, r: returned.append(r),
        allowed.is_set,
        _windows,
        3.0,
    )
    try:
        frame = DecodedFrame.from_rgb(
            source_session_id="a",
            frame_index=0,
            pts_sec=0.0,
            captured_at_utc=datetime.now(UTC),
            rgb=RGB,
        )
        decision = scheduler.evaluate_frame(
            source_session_id="a",
            pts_sec=0,
            captured_at_utc=frame.captured_at_utc,
            windows=_windows(),
        )
        dispatch.submit(frame, decision, RGB, RGB)
        assert detector.started.wait(timeout=2)
        allowed.clear()
        detector.block.set()
        dispatch.finish_session(cancel=True)
        sample = pool.metrics_for("a")
        assert sample is not None
        binding = sample["models"][0]["bindings"][0]
        assert binding["expired"] == 1 and binding["observed"] == 0
        assert not returned
    finally:
        dispatch.close()
        pool.release("a")


def test_failed_load_releases_all_candidates_and_allows_retry(pool: ModelPool) -> None:
    class Broken(Detector):
        def warmup(self) -> WarmupInfo:
            raise ValueError("bad weights")

    backend = Broken()
    with pytest.raises(ValueError, match="bad weights"):
        pool.acquire("a", KEY, ("old",), lambda: backend)
    pool.release("a")
    assert backend.close_count == 1
    healthy = Detector()
    pool.acquire("a", KEY, ("fixed",), lambda: healthy)
    with pytest.raises(ValueError, match="incompatible"):
        pool.acquire("b", KEY, ("new-version",), lambda: Detector())
    pool.release("a")
    assert healthy.close_count == 1


def test_no_frame_counts_are_monotonic_across_clock_and_pts_recovery(
    monkeypatch: pytest.MonkeyPatch,
) -> None:
    now = datetime.now(UTC)
    wall = [now]

    class Clock:
        @classmethod
        def now(cls, tz: Any = None) -> datetime:
            return wall[0]

    monkeypatch.setattr("app.worker.inference_metrics.datetime", Clock)
    stats = RunMetrics({"fire": _binding()})
    windows = ((now, now + timedelta(seconds=10)), (now, now + timedelta(seconds=10)))

    def check(offset: float, expected: int, missing: int) -> None:
        wall[0] = now + timedelta(seconds=offset)
        row = stats.snapshot(windows)[KEY][0]
        assert (row["expected"], row["noFrame"]) == (expected, missing)

    check(2.1, 2, 2)  # no stream yet
    stats.frame("s1", windows)
    stats.selected("fire", skipped=0)
    check(2.2, 3, 2)
    check(5.2, 5, 4)  # two overdue periods
    stats.frame("s1", windows)
    stats.selected("fire", skipped=2)  # same gaps detected by PTS
    check(5.3, 6, 4)
    check(8.3, 8, 6)
    stats.frame("s2", windows)
    stats.selected("fire", skipped=0)  # reconnected source rebases PTS
    check(8.4, 9, 6)
    check(60, 9, 6)  # schedule ended at second ten


def test_pts_jump_excludes_closed_windows_and_counts_overlaps_once() -> None:
    start = datetime.now(UTC)
    windows = [
        (start + timedelta(seconds=8), start + timedelta(seconds=14)),
        (start + timedelta(seconds=9), start + timedelta(seconds=12)),
    ]
    scheduler = SamplingScheduler([BindingSchedule("b", 1.0)])
    for pts in (0, 10):
        scheduler.evaluate_frame(
            source_session_id="s",
            pts_sec=pts,
            captured_at_utc=start + timedelta(seconds=pts),
            windows=windows,
        )
    row = scheduler.stats_for("b")
    assert (row.expected_samples, row.actual_samples, row.missed_samples) == (3, 1, 2)
    assert row.outside_window_skips == 8


def test_track_only_updates_excluded_from_business_counts(pool: ModelPool) -> None:
    detector = Detector()
    pool.acquire("a", KEY, ("same",), lambda: detector)
    scheduler = SamplingScheduler([BindingSchedule("fire", 1.0, 5.0)])
    dispatch = RunDispatch(
        pool, "a", {"fire": _binding()}, scheduler, lambda _, __: None, lambda: True, _windows, 3.0
    )
    try:
        for i in range(300):
            frame = DecodedFrame.from_rgb(
                source_session_id="a",
                frame_index=i,
                pts_sec=i / 5.0,
                captured_at_utc=datetime.now(UTC),
                rgb=RGB,
            )
            decision = scheduler.evaluate_frame(
                source_session_id="a",
                pts_sec=frame.pts_sec,
                captured_at_utc=frame.captured_at_utc,
                windows=_windows(),
            )
            dispatch.submit(frame, decision, RGB, RGB)
            assert pool.drain("a", cancel=False, timeout=2)
        sample = pool.metrics_for("a")
        assert sample is not None
        model = sample["models"][0]
        binding = model["bindings"][0]
        assert model["calls"] == 300
        assert binding["observed"] == binding["expected"] == 60
        assert not (binding["replaced"] or binding["expired"] or binding["failures"])
    finally:
        dispatch.close()
        pool.release("a")
