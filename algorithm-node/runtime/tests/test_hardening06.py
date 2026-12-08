"""Regression tests for ALGO-DEV-01 / ARCH-HARDENING-06 runtime fixes."""

from __future__ import annotations

import logging
import sys
import threading
import types
from collections.abc import Iterator
from datetime import UTC, datetime, timedelta
from pathlib import Path
from uuid import uuid4

import numpy as np
import pytest
from numpy.typing import NDArray

from app.config.settings import Settings
from app.decoding.decoder import DecodedFrame
from app.events.engine import EventEngine, EvidencePolicy, TriggeredEvent
from app.evidence import packager as packager_mod
from app.evidence.packager import EvidencePackager
from app.inference.backends.onnx import OnnxDetectorBackend
from app.inference.types import BoundingBox, Detection, InferenceResult
from app.model_loading.manifest import ModelManifest
from app.preview.publisher import PreviewPublisher, _FfmpegPushChannel
from app.sampling.scheduler import BindingSchedule, SamplingScheduler
from app.sources.media import _MonotonicPtsNormalizer, is_file_source
from app.tracking.iou_tracker import IoUTracker
from app.worker import pipeline as pipeline_mod
from app.worker.event_queue import PendingEventQueue


def _install_dummy_model(
    models_dir: Path, *, code: str, scenario: str, labels: dict[str, str]
) -> None:
    import json

    mdir = models_dir / code
    mdir.mkdir(parents=True, exist_ok=True)
    (mdir / "weights.onnx").write_bytes(f"fake-{code}".encode())
    (mdir / "manifest.json").write_text(
        json.dumps(
            {
                "modelCode": code,
                "name": code,
                "version": "1.0.0",
                "artifactPath": "weights.onnx",
                "labels": labels,
                "scenarios": [scenario],
                "scenarioRevisions": {scenario: "standard-1"},
            }
        ),
        encoding="utf-8",
    )


def test_is_file_source_windows_missing_path_fails_fast(
    tmp_path: Path, monkeypatch: pytest.MonkeyPatch
) -> None:
    missing_win = r"D:\nonexistent_folder_for_test\missing_clip.mp4"
    assert is_file_source(missing_win) is True
    assert is_file_source("rtsp://192.168.1.10/live") is False

    models_dir = tmp_path / "models"
    _install_dummy_model(models_dir, code="fire_v1", scenario="fire_detect", labels={"0": "fire"})

    class _StubBackend:
        def __init__(self, *_a: object, **_k: object) -> None:
            pass

        def load(self) -> None:
            pass

        def warmup(self) -> None:
            pass

        def close(self) -> None:
            pass

    monkeypatch.setattr("app.inference.backends.onnx.OnnxDetectorBackend", _StubBackend)
    events: list[dict[str, object]] = []
    rc = pipeline_mod.run_media_pipeline(
        {
            "assignmentId": "local-99",
            "taskVersion": 1,
            "runId": str(uuid4()),
            "streamUrl": missing_win,
            "runtimeConfig": {"modelsDir": str(models_dir), "stagingDir": str(tmp_path / "stg")},
        },
        {
            "scenarios": [{"taskScenarioId": "bind-01", "scenarioCode": "fire_detect"}],
        },
        threading.Event(),
        threading.Lock(),
        [],
        1.0,
        emit_fn=events.append,
    )
    assert rc == 1
    assert not any(ev.get("state") == "RECONNECTING" for ev in events)


def test_pts_normalizer_recovers_from_rollback_and_keeps_scheduler_moving() -> None:
    norm = _MonotonicPtsNormalizer(rollback_threshold_sec=1.0)
    t0 = datetime(2026, 12, 8, 9, 0, 0, tzinfo=UTC)
    windows = [(t0, t0 + timedelta(minutes=10))]
    sched = SamplingScheduler([BindingSchedule("b1", infer_fps=1.0, track_fps=0.0)])

    due_times: list[float] = []
    raw_sequence = [100.0, 100.5, 101.0, 100.8, 102.0, 2.0, 3.0, 4.0]
    for idx, raw_pts in enumerate(raw_sequence):
        pts_sec = norm.next_pts(raw_pts, frame_index=idx, fallback_step=0.5)
        if idx > 0:
            assert pts_sec >= due_times[-1] if due_times else pts_sec >= 0.0
        dec = sched.evaluate_frame(
            source_session_id="sess-wrap",
            pts_sec=pts_sec,
            captured_at_utc=t0 + timedelta(seconds=pts_sec),
            windows=windows,
        )
        if dec.due_bindings:
            due_times.append(pts_sec)

    # Normal sequence triggers at 0.0, 1.0, 2.0; post-rollback triggers at ~2.5, ~3.5, ~4.5.
    assert len(due_times) >= 5
    assert due_times[-1] > 3.0


def test_ffmpeg_push_channel_recovers_after_three_failures(
    monkeypatch: pytest.MonkeyPatch,
) -> None:
    ch = _FfmpegPushChannel("")
    now = [100.0]
    monkeypatch.setattr("app.preview.publisher.time.monotonic", lambda: now[0])

    spawn_attempts = 0

    class _FakeStdin:
        def write(self, data: bytes) -> int:
            return len(data)

        def flush(self) -> None:
            pass

        def close(self) -> None:
            pass

    class _FakeProc:
        def __init__(self) -> None:
            self.stdin = _FakeStdin()

        def poll(self) -> int | None:
            return None

        def terminate(self) -> None:
            pass

        def wait(self, timeout: float | None = None) -> int:
            return 0

        def kill(self) -> None:
            pass

    def _flaky_factory(_cmd: list[str]) -> _FakeProc:
        nonlocal spawn_attempts
        spawn_attempts += 1
        if spawn_attempts <= 4:
            raise OSError("ZLM offline")
        return _FakeProc()

    for step in (0.0, 2.0, 5.0, 10.0):
        now[0] = 100.0 + step
        ch.write(
            b"abc",
            run_id="r1",
            push_base_url="rtsp://127.0.0.1:8554/algo-preview",
            ffmpeg_bin="ffmpeg",
            width=160,
            height=90,
            output_fps=5.0,
            process_factory=_flaky_factory,
        )
    assert spawn_attempts == 4
    assert ch.fail_count == 4

    # 5th attempt succeeds after backoff (or manual reset_backoff via set_enabled).
    ch.reset_backoff()
    now[0] = 111.0
    ch.write(
        b"abc",
        run_id="r1",
        push_base_url="rtsp://127.0.0.1:8554/algo-preview",
        ffmpeg_bin="ffmpeg",
        width=160,
        height=90,
        output_fps=5.0,
        process_factory=_flaky_factory,
    )
    assert spawn_attempts == 5
    assert ch.proc is not None
    ch.stop()

    pub = PreviewPublisher(run_id="r2", mode="ALWAYS", push_base_url="", ffmpeg_bin="ffmpeg")
    try:
        pub._annotated_ch.fail_count = 5
        pub._annotated_ch.next_retry_mono = 999999.0
        pub.set_enabled(True, push_base_url="rtsp://127.0.0.1:8554/algo-preview")
        assert pub._annotated_ch.fail_count == 0
        assert pub._annotated_ch.next_retry_mono == 0.0
    finally:
        pub.close()


def test_iou_tracker_case_insensitive_and_readonly_match() -> None:
    tracker = IoUTracker(max_missed=1)
    box1 = BoundingBox(10.0, 10.0, 80.0, 180.0)
    det_upper = (
        Detection(0, " Person ", 0.9, box1, "m1", "a" * 64),
    )
    res1 = tracker.update(
        source_session_id="s1",
        frame_index=1,
        pts_sec=0.0,
        detections=det_upper,
        target_labels=frozenset({"person"}),
    )
    assert res1 == {0: 1}

    # match_readonly maps shifted overlap without creating track #2 or changing missed_updates.
    det_new_and_old = (
        Detection(0, "PERSON", 0.9, BoundingBox(12.0, 12.0, 82.0, 182.0), "m1", "a" * 64),
        Detection(1, "PERSON", 0.9, BoundingBox(300.0, 300.0, 360.0, 420.0), "m1", "a" * 64),
    )
    ro = tracker.match_readonly(
        source_session_id="s1",
        detections=det_new_and_old,
        target_labels=frozenset({"person"}),
    )
    assert ro == {0: 1}
    assert list(tracker.snapshot_tracks().keys()) == [1]


def test_independent_track_fps_in_scheduler_and_pipeline(
    tmp_path: Path, monkeypatch: pytest.MonkeyPatch
) -> None:
    t0 = datetime(2026, 12, 8, 9, 0, 0, tzinfo=UTC)
    windows = [(t0 - timedelta(seconds=5), t0 + timedelta(minutes=5))]

    # 1) Scheduler emits track_due at 4 FPS while infer due at 1 FPS.
    sched = SamplingScheduler([BindingSchedule("b1", infer_fps=1.0, track_fps=4.0)])
    infer_count = 0
    track_count = 0
    for i in range(8):
        pts = i * 0.25
        dec = sched.evaluate_frame(
            source_session_id="s1",
            pts_sec=pts,
            captured_at_utc=t0 + timedelta(seconds=pts),
            windows=windows,
        )
        infer_count += len(dec.due_bindings)
        track_count += len(dec.track_due_bindings)
    assert infer_count == 2
    assert track_count == 8

    # 2) Pipeline: trackFps=2, inferFps=1 on 4 frames -> detect 4x, track update 4x, eval 2x.
    models_dir = tmp_path / "models"
    _install_dummy_model(
        models_dir,
        code="helmet_v1",
        scenario="helmet_missing",
        labels={"0": "person", "1": "helmet"},
    )
    detect_calls = 0
    eval_calls = 0

    class _FakeBackend:
        def __init__(self, *_a: object, **_k: object) -> None:
            pass

        def load(self) -> None:
            pass

        def warmup(self) -> None:
            pass

        def detect(self, _rgb: NDArray[np.uint8], **kwargs: object) -> InferenceResult:
            nonlocal detect_calls
            detect_calls += 1
            fidx = int(kwargs.get("frame_index", 0) or 0)
            return InferenceResult(
                status="OK",
                model_code="helmet_v1",
                model_sha256="a" * 64,
                backend="onnx",
                provider="CPUExecutionProvider",
                frame_index=fidx,
                latency_ms=1.0,
                detections=(
                    Detection(
                        0,
                        "Person",
                        0.95,
                        BoundingBox(100.0 + fidx * 5.0, 50.0, 200.0 + fidx * 5.0, 250.0),
                        "helmet_v1",
                        "a" * 64,
                    ),
                ),
            )

        def close(self) -> None:
            pass

    class _FakeSource:
        def __init__(self, _url: str) -> None:
            pass

        def open_session(self) -> Iterator[DecodedFrame]:
            rgb = np.zeros((360, 640, 3), dtype=np.uint8)
            for i in range(4):
                yield DecodedFrame.from_rgb(
                    source_session_id="sess-track",
                    frame_index=i,
                    pts_sec=i * 0.5,
                    captured_at_utc=t0 + timedelta(seconds=i * 0.5),
                    rgb=rgb,
                )

        def close(self) -> None:
            pass

    from app.scenes.plugins.helmet_missing.plugin import HelmetMissingPlugin

    orig_eval = HelmetMissingPlugin.evaluate

    def _counting_eval(self: HelmetMissingPlugin, ctx: object) -> list[object]:
        nonlocal eval_calls
        eval_calls += 1
        return orig_eval(self, ctx)  # type: ignore[arg-type]

    monkeypatch.setattr("app.inference.backends.onnx.OnnxDetectorBackend", _FakeBackend)
    monkeypatch.setattr("app.sources.media.PyAvMediaSource", _FakeSource)
    monkeypatch.setattr("app.sources.media.is_file_source", lambda _url: True)
    monkeypatch.setattr(HelmetMissingPlugin, "evaluate", _counting_eval)

    emitted: list[dict[str, object]] = []
    win_dicts = [
        {
            "start": (t0 - timedelta(minutes=1)).isoformat(),
            "end": (t0 + timedelta(minutes=5)).isoformat(),
        }
    ]
    rc = pipeline_mod.run_media_pipeline(
        {
            "assignmentId": "local-track",
            "taskVersion": 1,
            "runId": str(uuid4()),
            "streamUrl": "sample.mp4",
            "runtimeConfig": {"modelsDir": str(models_dir), "stagingDir": str(tmp_path / "stg")},
        },
        {
            "scenarios": [
                {
                    "taskScenarioId": "bind-01",
                    "scenarioCode": "helmet_missing",
                    "inferFps": 1.0,
                    "trackFps": 2.0,
                    "params": {"confidence": 0.5, "holdSeconds": 0.0, "cooldownSeconds": 60.0},
                }
            ]
        },
        threading.Event(),
        threading.Lock(),
        win_dicts,
        5.0,
        emit_fn=emitted.append,
    )
    assert rc == 0
    assert detect_calls == 4
    assert eval_calls == 2


def test_consecutive_inference_errors_log_degrade_and_fail(
    tmp_path: Path, monkeypatch: pytest.MonkeyPatch, caplog: pytest.LogCaptureFixture
) -> None:
    models_dir = tmp_path / "models"
    _install_dummy_model(models_dir, code="fire_v1", scenario="fire_detect", labels={"0": "fire"})
    t0 = datetime(2026, 12, 8, 9, 0, 0, tzinfo=UTC)

    class _ErrBackend:
        def __init__(self, *_a: object, **_k: object) -> None:
            pass

        def load(self) -> None:
            pass

        def warmup(self) -> None:
            pass

        def detect(self, _rgb: NDArray[np.uint8], **kwargs: object) -> InferenceResult:
            return InferenceResult(
                status="PARSE_ERROR",
                model_code="fire_v1",
                model_sha256="a" * 64,
                backend="onnx",
                provider="CPUExecutionProvider",
                frame_index=int(kwargs.get("frame_index", 0) or 0),
                latency_ms=1.0,
                error_reason="bad tensor shape",
            )

        def close(self) -> None:
            pass

    class _FakeSource:
        def __init__(self, _url: str) -> None:
            pass

        def open_session(self) -> Iterator[DecodedFrame]:
            rgb = np.zeros((360, 640, 3), dtype=np.uint8)
            for i in range(6):
                yield DecodedFrame.from_rgb(
                    source_session_id="sess-err",
                    frame_index=i,
                    pts_sec=float(i),
                    captured_at_utc=t0 + timedelta(seconds=i),
                    rgb=rgb,
                )

        def close(self) -> None:
            pass

    monkeypatch.setattr("app.inference.backends.onnx.OnnxDetectorBackend", _ErrBackend)
    monkeypatch.setattr("app.sources.media.PyAvMediaSource", _FakeSource)
    monkeypatch.setattr("app.sources.media.is_file_source", lambda _url: True)

    emitted: list[dict[str, object]] = []
    windows = [
        {
            "start": (t0 - timedelta(minutes=1)).isoformat(),
            "end": (t0 + timedelta(minutes=5)).isoformat(),
        }
    ]
    with caplog.at_level(logging.WARNING, logger="streamfusion.worker.pipeline"):
        rc = pipeline_mod.run_media_pipeline(
            {
                "assignmentId": "local-err",
                "taskVersion": 1,
                "runId": str(uuid4()),
                "streamUrl": "clip.mp4",
                "runtimeConfig": {
                    "modelsDir": str(models_dir),
                    "stagingDir": str(tmp_path / "stg"),
                    "maxConsecutiveInferenceErrors": 3,
                },
            },
            {
                "scenarios": [{"taskScenarioId": "bind-01", "scenarioCode": "fire_detect"}],
            },
            threading.Event(),
            threading.Lock(),
            windows,
            5.0,
            emit_fn=emitted.append,
        )
    assert rc == 1
    degraded = [e for e in emitted if e.get("reasonCode") == "INFERENCE_ERROR"]
    assert len(degraded) >= 2
    assert any("bad tensor shape" in str(e.get("message")) for e in degraded)
    assert any("bad tensor shape" in rec.getMessage() for rec in caplog.records)


def test_event_queue_low_watermark_avoids_per_ack_scan(
    tmp_path: Path, monkeypatch: pytest.MonkeyPatch
) -> None:
    staging_dir = tmp_path / "staging"
    packager = EvidencePackager(staging_dir)
    policy = EvidencePolicy(save_raw_image=False, save_annotated_image=False)
    frame = np.zeros((32, 32, 3), dtype=np.uint8)
    t0 = datetime(2026, 12, 8, 9, 0, 0, tzinfo=UTC)
    engine = EventEngine(assignment_id="local-1", task_version=1, run_id="run-lwm")

    eids: list[str] = []
    for idx in range(6):
        ev = engine.process(
            binding_id="b1",
            scenario_code="fire_detect",
            source_session_id="s1",
            frame_index=idx,
            pts_sec=float(idx * 2),
            observed_at_utc=t0 + timedelta(seconds=idx * 2),
            hold_seconds=0.0,
            cooldown_seconds=0.0,
            model_code="fire",
            model_sha256="a" * 64,
            judgments=[
                pipeline_mod.__dict__.get("__unused")
                or __import__("app.scenes.base", fromlist=["SubjectJudgment"]).SubjectJudgment(
                    f"label:fire:{idx}",
                    "VIOLATION",
                    "FIRE_DETECTED",
                    0.9,
                    BoundingBox(1.0, 1.0, 20.0, 20.0),
                )
            ],
            evidence_policy=policy,
            clear_seconds=0.0,
        )[0]
        packager.stage_event(ev, frame_rgb=frame)
        eids.append(ev.event_id)

    queue = PendingEventQueue(staging_dir, page_size=4)
    queue.load_initial()
    assert len(queue.list_pending()) == 4

    scan_calls = 0
    orig_load = EvidencePackager.load_unacked

    def _spy_load(sdir: Path, *, limit: int = 512) -> list[dict[str, object]]:
        nonlocal scan_calls
        scan_calls += 1
        return orig_load(sdir, limit=limit)

    monkeypatch.setattr(EvidencePackager, "load_unacked", staticmethod(_spy_load))

    # First ack leaves 3 items (> low watermark 2): no disk scan.
    queue.ack(eids[0])
    assert scan_calls == 0
    assert len(queue.list_pending()) == 3

    # Second ack hits low watermark 2: triggers refill up to page_size=4.
    queue.ack(eids[1])
    assert scan_calls == 1
    assert len(queue.list_pending()) == 4

    for eid in queue.list_pending():
        queue.ack(str(eid["eventId"]))
    assert queue.list_pending() == []


def test_evidence_packager_orphan_cleanup_and_cached_quota(
    tmp_path: Path, monkeypatch: pytest.MonkeyPatch
) -> None:
    staging_dir = tmp_path / "staging"
    packager = EvidencePackager(staging_dir, max_bytes=1024 * 1024)
    rgb = np.full((64, 64, 3), 120, dtype=np.uint8)
    t0 = datetime(2026, 12, 8, 9, 0, 0, tzinfo=UTC)

    scan_count = 0
    orig_dir_bytes = packager_mod._dir_bytes

    def _spy_dir_bytes(root: Path) -> int:
        nonlocal scan_count
        scan_count += 1
        return orig_dir_bytes(root)

    monkeypatch.setattr(packager_mod, "_dir_bytes", _spy_dir_bytes)

    ev1 = TriggeredEvent(
        event_id=str(uuid4()),
        assignment_id="local-1",
        task_version=1,
        run_id="run-orphan",
        binding_id="b1",
        scenario_code="fire_detect",
        subject_key="label:fire",
        observed_at_utc=t0,
        pts_sec=0.0,
        frame_index=1,
        source_session_id="s1",
        model_code="fire",
        model_sha256="a" * 64,
        confidence=0.9,
        reason_code="FIRE_DETECTED",
        overlays=(),
        evidence_policy=EvidencePolicy(save_raw_image=True, save_annotated_image=True),
    )
    ev2 = TriggeredEvent(**{**ev1.__dict__, "event_id": str(uuid4()), "frame_index": 2})

    packager.stage_event(ev1, frame_rgb=rgb)
    packager.stage_event(ev2, frame_rgb=rgb)
    # Initial scan once; second event uses cached count without re-walking disk.
    assert scan_count == 1

    # mark_acked removes leftover .jpg files and empty run_id directory cleanly.
    EvidencePackager.mark_acked(staging_dir, ev1.event_id)
    assert not (staging_dir / "run-orphan" / ev1.event_id).exists()
    EvidencePackager.mark_acked(staging_dir, ev2.event_id)
    assert not (staging_dir / "run-orphan").exists()


def test_onnx_backend_applies_session_thread_limits(
    tmp_path: Path, monkeypatch: pytest.MonkeyPatch
) -> None:
    weights = tmp_path / "model.onnx"
    weights.write_bytes(b"onnx")
    manifest = ModelManifest(
        modelCode="fire_v1",
        name="fire",
        version="1.0.0",
        artifactPath="model.onnx",
        labels={"0": "fire"},
        scenarios=["fire_detect"],
    )

    captured: dict[str, object] = {}

    class _FakeSessOpts:
        intra_op_num_threads: int = 0
        inter_op_num_threads: int = 0

    class _FakeInput:
        name = "images"

    class _FakeSession:
        def __init__(
            self,
            _path: str,
            *,
            sess_options: _FakeSessOpts | None = None,
            providers: list[str] | None = None,
        ) -> None:
            captured["sess_options"] = sess_options
            captured["providers"] = providers

        def get_providers(self) -> list[str]:
            return ["CPUExecutionProvider"]

        def get_inputs(self) -> list[_FakeInput]:
            return [_FakeInput()]

    fake_ort = types.ModuleType("onnxruntime")
    fake_ort.SessionOptions = _FakeSessOpts  # type: ignore[attr-defined]
    fake_ort.InferenceSession = _FakeSession  # type: ignore[attr-defined]
    fake_ort.get_available_providers = lambda: ["CPUExecutionProvider"]  # type: ignore[attr-defined]
    monkeypatch.setitem(sys.modules, "onnxruntime", fake_ort)

    backend = OnnxDetectorBackend(
        manifest,
        weights,
        "a" * 64,
        device_preference="cpu",
        intra_threads=3,
        inter_threads=2,
    )
    backend.load()
    opts = captured["sess_options"]
    assert isinstance(opts, _FakeSessOpts)
    assert opts.intra_op_num_threads == 3
    assert opts.inter_op_num_threads == 2

    cfg_default = Settings(_env_file=None, work_dir=tmp_path)
    assert cfg_default.onnx_intra_threads == 0
    assert cfg_default.onnx_inter_threads == 1
