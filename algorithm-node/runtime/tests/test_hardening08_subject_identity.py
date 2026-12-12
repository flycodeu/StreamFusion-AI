"""Acceptance & regression tests for ALGO-DEV-01 / ARCH-HARDENING-08."""

from __future__ import annotations

import json
import logging
import threading
from collections.abc import Iterator
from datetime import UTC, datetime, timedelta
from pathlib import Path
from uuid import uuid4

import numpy as np
import pytest
from numpy.typing import NDArray

from app.decoding.decoder import DecodedFrame
from app.events.engine import EventEngine, EvidencePolicy, TriggeredEvent
from app.inference.types import BoundingBox, Detection, InferenceResult
from app.scenes.base import EvaluationContext, ScenarioPlugin, SubjectJudgment
from app.scenes.plugins.helmet_missing.plugin import HelmetMissingPlugin
from app.scenes.registry import create_scene_plugin, requires_subject_tracking
from app.worker import pipeline as pipeline_mod

_MODEL = "human_safety_multitask_v4"
_SHA = "a" * 64
_BOX_A = BoundingBox(80.0, 100.0, 200.0, 420.0)
_BOX_B = BoundingBox(680.0, 110.0, 800.0, 430.0)


def _eval_and_process(
    *,
    plugin: ScenarioPlugin,
    engine: EventEngine,
    frame_index: int,
    pts_sec: float,
    t0: datetime,
    det: Detection,
    track_ids: dict[int, int],
    hold_seconds: float = 2.0,
    cooldown_seconds: float = 60.0,
) -> tuple[list[SubjectJudgment], list[TriggeredEvent]]:
    res = InferenceResult(
        status="OK",
        model_code=_MODEL,
        model_sha256=_SHA,
        backend="onnxruntime",
        provider="CPUExecutionProvider",
        frame_index=frame_index,
        latency_ms=8.0,
        detections=(det,),
    )
    ctx = EvaluationContext(
        binding_id="b1",
        scenario_code=plugin.scenario_code,
        source_session_id="sess-accept",
        frame_index=frame_index,
        pts_sec=pts_sec,
        frame_width=1280,
        frame_height=720,
        inference=res,
        track_ids=track_ids,
        params={
            "confidence": 0.5,
            "holdSeconds": hold_seconds,
            "cooldownSeconds": cooldown_seconds,
        },
        hit_rule="BOTTOM_CENTER",
        overlap_fraction=None,
        regions=[],
    )
    judgments = plugin.evaluate(ctx)
    events = engine.process(
        binding_id="b1",
        scenario_code=plugin.scenario_code,
        source_session_id="sess-accept",
        frame_index=frame_index,
        pts_sec=pts_sec,
        observed_at_utc=t0 + timedelta(seconds=pts_sec),
        hold_seconds=hold_seconds,
        cooldown_seconds=cooldown_seconds,
        model_code=_MODEL,
        model_sha256=_SHA,
        judgments=judgments,
        evidence_policy=EvidencePolicy(save_raw_image=False, save_annotated_image=False),
        max_gap_seconds=3.0,
        clear_seconds=3.0,
    )
    return judgments, events


@pytest.mark.parametrize(
    ("tracks", "hold", "expected_frames"),
    [({}, 2, []), ({}, 0, [0]), ({0: 7}, 2, [2])],
)
def test_vehicle_hold_requires_tracking_but_keeps_single_frame_events(
    tracks: dict[int, int], hold: int, expected_frames: list[int]
) -> None:
    plugin = create_scene_plugin("vehicle_recognition", expected_model_code=_MODEL)
    assert requires_subject_tracking(plugin.scenario_code)
    engine = EventEngine(assignment_id="local-1", task_version=1, run_id="run-vehicle")
    fired: list[int] = []
    for idx in range(10):
        judgments, events = _eval_and_process(
            plugin=plugin,
            engine=engine,
            frame_index=idx + 1,
            pts_sec=float(idx),
            t0=datetime(2026, 12, 12, tzinfo=UTC),
            det=Detection(2, "car", 0.9, _BOX_A, _MODEL, _SHA),
            track_ids=tracks,
            hold_seconds=hold,
        )
        assert len(judgments) == 1 and len(judgments[0].overlays) == 1
        fired.extend(idx for _ in events)
    assert fired == expected_frames


def test_untracked_abb_never_transfers_hold_timer_between_persons() -> None:
    """Acceptance: A -> B -> B without reliable track IDs must NOT alarm at t=2s."""
    t0 = datetime(2026, 12, 8, 13, 0, 0, tzinfo=UTC)
    det_a_person = Detection(5, "person", 0.92, _BOX_A, _MODEL, _SHA)
    det_b_person = Detection(5, "person", 0.94, _BOX_B, _MODEL, _SHA)
    det_a_neg = Detection(0, "no_helmet", 0.91, _BOX_A, _MODEL, _SHA)
    det_b_neg = Detection(0, "no_helmet", 0.93, _BOX_B, _MODEL, _SHA)

    for plugin, seq in (
        (
            HelmetMissingPlugin(expected_model_code=_MODEL, infer_missing_from_person=True),
            (det_a_person, det_b_person, det_b_person),
        ),
        (
            HelmetMissingPlugin(expected_model_code=_MODEL, infer_missing_from_person=False),
            (det_a_neg, det_b_neg, det_b_neg),
        ),
    ):
        engine = EventEngine(assignment_id="local-1", task_version=1, run_id="run-abb-0")
        fired_total: list[object] = []
        for idx, det in enumerate(seq):
            judgments, events = _eval_and_process(
                plugin=plugin,
                engine=engine,
                frame_index=idx + 1,
                pts_sec=float(idx),
                t0=t0,
                det=det,
                track_ids={},
                hold_seconds=2.0,
            )
            assert len(judgments) == 1
            assert judgments[0].identity_stable is False
            assert len(judgments[0].overlays) == 1
            fired_total.extend(events)
        assert fired_total == []
        assert engine.active_timer_count() == 0


def test_split_tracks_vs_same_track_and_drop_transition() -> None:
    """Acceptance: A(track:1)->B(track:2)->B(track:2) delays until B hits 2s; AAA alarms."""
    t0 = datetime(2026, 12, 8, 13, 0, 0, tzinfo=UTC)
    det_a = Detection(5, "person", 0.92, _BOX_A, _MODEL, _SHA)
    det_b = Detection(5, "person", 0.94, _BOX_B, _MODEL, _SHA)
    plugin = HelmetMissingPlugin(expected_model_code=_MODEL, infer_missing_from_person=True)

    # 1. A(track:1, t=0) -> B(track:2, t=1) -> B(track:2, t=2): NO alarm at t=2s.
    #    B(track:2, t=3): B itself reaches holdSeconds=2 -> alarms with track:2.
    engine_split = EventEngine(assignment_id="local-2", task_version=1, run_id="run-split")
    steps_split = [
        (0.0, det_a, {0: 1}),
        (1.0, det_b, {0: 2}),
        (2.0, det_b, {0: 2}),
    ]
    for idx, (pts, det, tids) in enumerate(steps_split):
        _, evs = _eval_and_process(
            plugin=plugin,
            engine=engine_split,
            frame_index=idx + 1,
            pts_sec=pts,
            t0=t0,
            det=det,
            track_ids=tids,
            hold_seconds=2.0,
        )
        assert evs == []
    _, evs_b_2s = _eval_and_process(
        plugin=plugin,
        engine=engine_split,
        frame_index=4,
        pts_sec=3.0,
        t0=t0,
        det=det_b,
        track_ids={0: 2},
        hold_seconds=2.0,
    )
    assert len(evs_b_2s) == 1
    assert evs_b_2s[0].subject_key == "track:2"

    # 2. A(track:1) -> A(track:1) -> A(track:1): alarms at t=2s with track:1.
    engine_same = EventEngine(assignment_id="local-3", task_version=1, run_id="run-aaa")
    fired_pts: list[float] = []
    for idx in range(3):
        _, evs = _eval_and_process(
            plugin=plugin,
            engine=engine_same,
            frame_index=idx + 1,
            pts_sec=float(idx),
            t0=t0,
            det=det_a,
            track_ids={0: 1},
            hold_seconds=2.0,
        )
        if evs:
            fired_pts.append(float(idx))
            assert evs[0].subject_key == "track:1"
    assert fired_pts == [2.0]

    # 3. Tracked A(track:1, t=0) -> dropped({}, t=1) -> dropped B({}, t=2): NO alarm.
    engine_drop = EventEngine(assignment_id="local-4", task_version=1, run_id="run-drop")
    for idx, (pts, det, tids) in enumerate(
        [(0.0, det_a, {0: 1}), (1.0, det_a, {}), (2.0, det_b, {})]
    ):
        _, evs = _eval_and_process(
            plugin=plugin,
            engine=engine_drop,
            frame_index=idx + 1,
            pts_sec=pts,
            t0=t0,
            det=det,
            track_ids=tids,
            hold_seconds=2.0,
        )
        assert evs == []


def test_untracked_hold_zero_fires_immediately_with_binding_cooldown() -> None:
    """When holdSeconds=0 and untracked, immediate alert honors binding-level cooldown."""
    t0 = datetime(2026, 12, 8, 13, 0, 0, tzinfo=UTC)
    plugin = HelmetMissingPlugin(expected_model_code=_MODEL, infer_missing_from_person=True)
    engine = EventEngine(assignment_id="local-5", task_version=1, run_id="run-zero-hold")
    det_a = Detection(5, "person", 0.92, _BOX_A, _MODEL, _SHA)
    det_b = Detection(5, "person", 0.94, _BOX_B, _MODEL, _SHA)

    _, e0 = _eval_and_process(
        plugin=plugin,
        engine=engine,
        frame_index=1,
        pts_sec=0.0,
        t0=t0,
        det=det_a,
        track_ids={},
        hold_seconds=0.0,
        cooldown_seconds=60.0,
    )
    assert len(e0) == 1

    # Suppressed during 60s binding cooldown even for different untracked det_b.
    for idx, pts in ((2, 1.0), (3, 15.0)):
        _, suppressed = _eval_and_process(
            plugin=plugin,
            engine=engine,
            frame_index=idx,
            pts_sec=pts,
            t0=t0,
            det=det_b,
            track_ids={},
            hold_seconds=0.0,
            cooldown_seconds=60.0,
        )
        assert suppressed == []

    # After cooldown expires, fires again.
    _, e_after = _eval_and_process(
        plugin=plugin,
        engine=engine,
        frame_index=4,
        pts_sec=60.0,
        t0=t0,
        det=det_b,
        track_ids={},
        hold_seconds=0.0,
        cooldown_seconds=60.0,
    )
    assert len(e_after) == 1
    assert engine.active_timer_count() == 0


def test_pipeline_track_fps_zero_abb_logs_warning_and_emits_no_event(
    tmp_path: Path, monkeypatch: pytest.MonkeyPatch, caplog: pytest.LogCaptureFixture
) -> None:
    assert requires_subject_tracking("helmet_missing") is True
    assert requires_subject_tracking("fire_detect") is False

    models_dir = tmp_path / "models"
    mdir = models_dir / _MODEL
    mdir.mkdir(parents=True, exist_ok=True)
    (mdir / "weights.onnx").write_bytes(b"fake")
    (mdir / "manifest.json").write_text(
        json.dumps(
            {
                "modelCode": _MODEL,
                "name": _MODEL,
                "artifactPath": "weights.onnx",
                "labels": {"4": "helmet", "5": "person"},
                "scenarios": ["helmet_missing"],
            }
        ),
        encoding="utf-8",
    )

    t0 = datetime(2026, 12, 8, 13, 0, 0, tzinfo=UTC)
    boxes = [_BOX_A, _BOX_B, _BOX_B]

    class _FakeBackend:
        def __init__(self, *_a: object, **_k: object) -> None:
            self.idx = 0

        def load(self) -> None:
            pass

        def warmup(self) -> None:
            pass

        def detect(
            self, _rgb: NDArray[np.uint8], *, frame_index: int = 0, **kwargs: object
        ) -> InferenceResult:
            box = boxes[min(self.idx, len(boxes) - 1)]
            self.idx += 1
            return InferenceResult(
                status="OK",
                model_code=_MODEL,
                model_sha256=_SHA,
                backend="onnx",
                provider="CPUExecutionProvider",
                frame_index=frame_index,
                latency_ms=1.0,
                detections=(Detection(5, "person", 0.93, box, _MODEL, _SHA),),
            )

        def close(self) -> None:
            pass

    class _FakeSource:
        def __init__(self, _url: str) -> None:
            pass

        def open_session(self) -> Iterator[DecodedFrame]:
            rgb = np.zeros((720, 1280, 3), dtype=np.uint8)
            for i in range(3):
                yield DecodedFrame.from_rgb(
                    source_session_id="sess-pipe",
                    frame_index=i + 1,
                    pts_sec=float(i),
                    captured_at_utc=t0 + timedelta(seconds=i),
                    rgb=rgb,
                )

        def close(self) -> None:
            pass

    monkeypatch.setattr("app.inference.backends.onnx.OnnxDetectorBackend", _FakeBackend)
    monkeypatch.setattr("app.sources.media.PyAvMediaSource", _FakeSource)
    monkeypatch.setattr("app.sources.media.is_file_source", lambda _u: True)

    emitted: list[dict[str, object]] = []
    windows = [(t0 - timedelta(minutes=1), t0 + timedelta(minutes=5))]
    with caplog.at_level(logging.WARNING, logger="streamfusion.worker.pipeline"):
        rc = pipeline_mod.run_media_pipeline(
            {
                "assignmentId": "local-abb",
                "taskVersion": 1,
                "runId": str(uuid4()),
                "streamUrl": "sample.mp4",
                "runtimeConfig": {
                    "modelsDir": str(models_dir),
                    "stagingDir": str(tmp_path / "stg"),
                },
            },
            {
                "scenarios": [
                    {
                        "taskScenarioId": "bind-01",
                        "scenarioCode": "helmet_missing",
                        "inferFps": 1.0,
                        "trackFps": 0.0,
                        "params": {"confidence": 0.5, "holdSeconds": 2.0, "cooldownSeconds": 60.0},
                    }
                ]
            },
            threading.Event(),
            threading.Lock(),
            windows,
            5.0,
            emit_fn=emitted.append,
        )

    assert rc == 0
    assert not any(ev.get("type") == "event" for ev in emitted)
    assert any("Tracking disabled (trackFps=0)" in rec.getMessage() for rec in caplog.records)
