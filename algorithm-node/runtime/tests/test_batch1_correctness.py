from __future__ import annotations

import json
import os
import threading
import time
from collections.abc import Iterator
from datetime import UTC, datetime, timedelta
from pathlib import Path
from uuid import uuid4

import numpy as np
import pytest
from fastapi.testclient import TestClient
from numpy.typing import NDArray
from PIL import Image

from app.events.engine import EventEngine, EvidencePolicy
from app.evidence.packager import EvidencePackager
from app.inference.types import BoundingBox, Detection, InferenceResult
from app.main import create_app
from app.preview.publisher import PreviewPublisher
from app.sampling.scheduler import BindingSchedule
from app.scenes.base import SubjectJudgment
from app.settings import Settings
from app.tracking.iou_tracker import IoUTracker
from app.worker import runner
from app.worker.event_queue import PendingEventQueue


def _install_dummy_model(
    models_dir: Path, *, code: str, scenario: str, labels: dict[str, str]
) -> None:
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


def test_real_stream_rejects_duplicate_binding_id_and_missing_model(tmp_path: Path) -> None:
    models_dir = tmp_path / "models"
    _install_dummy_model(
        models_dir,
        code="helmet_v1",
        scenario="helmet_missing",
        labels={"0": "person", "1": "helmet"},
    )
    settings = Settings(_env_file=None, work_dir=tmp_path, models_dir=models_dir, max_restarts=3)

    # Case 1: duplicate taskScenarioId -> exit 2 DUPLICATE_BINDING_ID, no restarts.
    dup_payload = {
        "runId": str(uuid4()),
        "agentInstanceId": "local-1",
        "assignmentId": "local-1",
        "taskId": "local-1",
        "taskVersion": 1,
        "assignmentEpoch": 1,
        "sha256": "a" * 64,
        "streamUrl": str(tmp_path / "video.mp4"),
        "spec": {
            "taskId": "local-1",
            "scenarios": [
                {"taskScenarioId": "bind-03", "scenarioCode": "helmet_missing"},
                {"taskScenarioId": "bind-03", "scenarioCode": "helmet_missing"},
            ],
        },
        "windows": [],
    }
    # Case 2: 2 bindings, only 1 model installed (fire_detect missing) -> exit 2 MODEL_MISSING.
    missing_payload = {
        "runId": str(uuid4()),
        "agentInstanceId": "local-1",
        "assignmentId": "local-2",
        "taskId": "local-2",
        "taskVersion": 1,
        "assignmentEpoch": 1,
        "sha256": "b" * 64,
        "streamUrl": str(tmp_path / "video.mp4"),
        "spec": {
            "taskId": "local-2",
            "scenarios": [
                {"taskScenarioId": "bind-01", "scenarioCode": "helmet_missing"},
                {"taskScenarioId": "bind-02", "scenarioCode": "fire_detect"},
            ],
        },
        "windows": [],
    }

    with TestClient(create_app(settings)) as client:
        assert client.post("/internal/runtime/v1/runs", json=dup_payload).status_code == 201
        deadline = time.monotonic() + 8.0
        dup_status: dict[str, object] = {}
        while time.monotonic() < deadline:
            dup_status = client.get(f"/internal/runtime/v1/runs/{dup_payload['runId']}").json()
            if dup_status.get("actualState") in {"FAILED", "STOPPED"}:
                break
            time.sleep(0.05)
        assert dup_status["actualState"] == "FAILED"
        assert dup_status["reasonCode"] == "DUPLICATE_BINDING_ID"
        assert dup_status["restartCount"] == 0

        assert client.post("/internal/runtime/v1/runs", json=missing_payload).status_code == 201
        deadline = time.monotonic() + 8.0
        miss_status: dict[str, object] = {}
        while time.monotonic() < deadline:
            miss_status = client.get(f"/internal/runtime/v1/runs/{missing_payload['runId']}").json()
            if miss_status.get("actualState") in {"FAILED", "STOPPED"}:
                break
            time.sleep(0.05)
        assert miss_status["actualState"] == "FAILED"
        assert miss_status["reasonCode"] == "MODEL_MISSING"
        assert miss_status["restartCount"] == 0


def test_sampling_scheduler_preserves_low_fps_every_hour() -> None:
    sched = BindingSchedule("b_hour", 1.0 / 3600.0, track_fps=0.0)
    assert sched.step_seconds == pytest.approx(3600.0)
    assert sched.track_fps == 0.0


def test_per_model_tracker_isolation_and_velocity_fallback_at_1fps() -> None:
    person_tracker = IoUTracker(max_missed=3)
    fire_tracker = IoUTracker(max_missed=3)
    person_box = BoundingBox(100.0, 100.0, 160.0, 260.0)
    person_det = (
        Detection(
            class_id=0,
            label="person",
            confidence=0.9,
            bbox=person_box,
            model_code="helmet_v1",
            model_sha256="a" * 64,
        ),
    )

    t1 = person_tracker.update(
        source_session_id="s1",
        frame_index=1,
        pts_sec=0.0,
        detections=person_det,
        target_labels=frozenset({"person"}),
    )
    assert t1 == {0: 1}

    # Five empty fire frames updated on fire_tracker never evict person_tracker's track_id=1.
    for idx in range(2, 7):
        fire_tracker.update(
            source_session_id="s1",
            frame_index=idx,
            pts_sec=float(idx),
            detections=(),
            target_labels=frozenset({"fire"}),
        )

    # Person walked horizontally so IoU == 0 between 1-FPS steps, still within 1.5x box scale.
    moved_box = BoundingBox(180.0, 100.0, 240.0, 260.0)
    t2 = person_tracker.update(
        source_session_id="s1",
        frame_index=7,
        pts_sec=1.0,
        detections=(
            Detection(
                class_id=0,
                label="person",
                confidence=0.9,
                bbox=moved_box,
                model_code="helmet_v1",
                model_sha256="a" * 64,
            ),
        ),
        target_labels=frozenset({"person"}),
    )
    assert t2 == {0: 1}


def test_event_engine_gap_reset_active_episode_no_spam_and_memory_gc() -> None:
    t0 = datetime(2026, 12, 7, 10, 0, 0, tzinfo=UTC)
    engine = EventEngine(assignment_id="local-1", task_version=1, run_id="run-1")
    policy = EvidencePolicy(save_raw_image=False, save_annotated_image=True)
    box = BoundingBox(100.0, 100.0, 200.0, 300.0)

    def _step(pts: float, subject_key: str, verdict: str = "VIOLATION") -> list[object]:
        return list(
            engine.process(
                binding_id="b1",
                scenario_code="helmet_missing",
                source_session_id="s1",
                frame_index=int(pts) + 1,
                pts_sec=pts,
                observed_at_utc=t0 + timedelta(seconds=pts),
                hold_seconds=2.0,
                cooldown_seconds=5.0,
                model_code="m1",
                model_sha256="a" * 64,
                judgments=[SubjectJudgment(subject_key, verdict, "NO_HELMET", 0.9, box)],
                evidence_policy=policy,
                max_gap_seconds=5.0,
                clear_seconds=3.0,
            )
        )

    # 1. Hit at 0s and next hit at 30s -> gap > max_gap_seconds resets holdSeconds; must NOT fire.
    assert _step(0.0, "track:1") == []
    assert _step(30.0, "track:1") == []

    # 2. Continuous presence fires once at 32s (OPEN->ACTIVE), stays silent past 5s cooldown.
    assert len(_step(32.0, "track:1")) == 1
    assert _step(35.0, "track:1") == []
    assert _step(40.0, "track:1") == []

    # 3. Leave (COMPLIANT) for >= clear_seconds=3s resolves ACTIVE episode, then re-violate fires.
    assert _step(41.0, "track:1", "COMPLIANT") == []
    assert _step(44.5, "track:1", "COMPLIANT") == []
    assert _step(45.0, "track:1", "VIOLATION") == []
    assert len(_step(47.0, "track:1", "VIOLATION")) == 1

    # 4. Create 1000 departed subjects, advance time beyond retention/cooldown -> timers GC'd to 0.
    many = [
        SubjectJudgment(f"track:{i}", "VIOLATION", "NO_HELMET", 0.9, box) for i in range(10, 1010)
    ]
    engine.process(
        binding_id="b1",
        scenario_code="helmet_missing",
        source_session_id="s1",
        frame_index=100,
        pts_sec=100.0,
        observed_at_utc=t0 + timedelta(seconds=100),
        hold_seconds=2.0,
        cooldown_seconds=5.0,
        model_code="m1",
        model_sha256="a" * 64,
        judgments=many,
        evidence_policy=policy,
        max_gap_seconds=5.0,
        clear_seconds=3.0,
    )
    assert engine.active_timer_count() >= 1000
    engine.process(
        binding_id="b1",
        scenario_code="helmet_missing",
        source_session_id="s1",
        frame_index=120,
        pts_sec=120.0,
        observed_at_utc=t0 + timedelta(seconds=120),
        hold_seconds=2.0,
        cooldown_seconds=5.0,
        model_code="m1",
        model_sha256="a" * 64,
        judgments=[],
        evidence_policy=policy,
        max_gap_seconds=5.0,
        clear_seconds=3.0,
    )
    assert engine.active_timer_count() == 0


def test_pending_event_queue_refills_disk_backlog_over_512(tmp_path: Path) -> None:
    staging_dir = tmp_path / "staging"
    packager = EvidencePackager(staging_dir)
    policy = EvidencePolicy(save_raw_image=False, save_annotated_image=False)
    frame = np.zeros((32, 32, 3), dtype=np.uint8)
    t0 = datetime(2026, 12, 7, 10, 0, 0, tzinfo=UTC)
    engine = EventEngine(assignment_id="local-1", task_version=1, run_id="run-515")

    total = 515
    for idx in range(total):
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
                SubjectJudgment(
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

    queue = PendingEventQueue(staging_dir, page_size=512)
    queue.load_initial()
    delivered: set[str] = set()
    first_page = queue.list_pending()
    assert len(first_page) == 512

    while True:
        batch = queue.list_pending()
        if not batch:
            break
        for item in batch:
            eid = str(item["eventId"])
            delivered.add(eid)
            queue.ack(eid)

    assert len(delivered) == total
    assert EvidencePackager.load_unacked(staging_dir, limit=100) == []


def test_evidence_raw_keeps_native_resolution_and_staging_error_does_not_abort(
    tmp_path: Path, monkeypatch: pytest.MonkeyPatch
) -> None:
    t0 = datetime(2026, 12, 7, 10, 0, 0, tzinfo=UTC)
    raw_rgb = np.zeros((1080, 1920, 3), dtype=np.uint8)
    infer_rgb = np.zeros((360, 640, 3), dtype=np.uint8)
    packager = EvidencePackager(tmp_path / "staging")
    engine = EventEngine(assignment_id="local-1", task_version=1, run_id="run-res")
    ev = engine.process(
        binding_id="b1",
        scenario_code="fire_detect",
        source_session_id="s1",
        frame_index=1,
        pts_sec=0.0,
        observed_at_utc=t0,
        hold_seconds=0.0,
        cooldown_seconds=10.0,
        model_code="fire",
        model_sha256="a" * 64,
        judgments=[
            SubjectJudgment(
                "label:fire",
                "VIOLATION",
                "FIRE_DETECTED",
                0.9,
                BoundingBox(10.0, 10.0, 80.0, 80.0),
            )
        ],
        evidence_policy=EvidencePolicy(save_raw_image=True, save_annotated_image=True),
    )[0]
    delivery = packager.stage_event(ev, frame_rgb=infer_rgb, raw_frame_rgb=raw_rgb)
    imgs = {img["kind"]: Path(img["path"]) for img in delivery["images"]}
    with Image.open(imgs["RAW_IMAGE"]) as raw_img:
        assert raw_img.size == (1920, 1080)
    with Image.open(imgs["ANNOTATED_IMAGE"]) as ann_img:
        assert ann_img.size == (640, 360)

    # Staging OSError in run_media_pipeline must be caught & logged without stopping stream loop.
    models_dir = tmp_path / "models"
    _install_dummy_model(models_dir, code="fire_v1", scenario="fire_detect", labels={"0": "fire"})
    stop_event = threading.Event()
    calls = 0

    class FakeBackend:
        def __init__(self, *_a: object, **_k: object) -> None:
            pass

        def load(self) -> None:
            pass

        def warmup(self) -> None:
            pass

        def detect(self, _rgb: NDArray[np.uint8], **_k: object) -> InferenceResult:
            nonlocal calls
            calls += 1
            if calls >= 2:
                stop_event.set()
            return InferenceResult(
                status="OK",
                model_code="fire_v1",
                model_sha256="b" * 64,
                backend="onnx",
                provider="CPUExecutionProvider",
                frame_index=calls,
                latency_ms=1.0,
                detections=(
                    Detection(
                        class_id=0,
                        label="fire",
                        confidence=0.9,
                        bbox=BoundingBox(20.0, 20.0, 120.0, 120.0),
                        model_code="fire_v1",
                        model_sha256="b" * 64,
                    ),
                ),
            )

        def close(self) -> None:
            pass

    class FakeSource:
        def __init__(self, _url: str) -> None:
            pass

        def open_session(self) -> Iterator[object]:
            from app.decoding.decoder import DecodedFrame

            for i in range(2):
                yield DecodedFrame.from_rgb(
                    source_session_id="sess-io",
                    frame_index=i + 1,
                    pts_sec=float(i),
                    captured_at_utc=t0 + timedelta(seconds=i),
                    rgb=infer_rgb,
                )

        def close(self) -> None:
            pass

    monkeypatch.setattr("app.inference.backends.onnx.OnnxDetectorBackend", FakeBackend)
    monkeypatch.setattr("app.sources.media.PyAvMediaSource", FakeSource)
    monkeypatch.setattr("app.sources.media.is_file_source", lambda _url: False)
    monkeypatch.setattr(
        EvidencePackager,
        "stage_event",
        lambda *_a, **_k: (_ for _ in ()).throw(OSError("disk full")),
    )
    monkeypatch.setattr(runner, "_emit", lambda _msg: None)

    windows = [
        {
            "start": (t0 - timedelta(minutes=1)).isoformat(),
            "end": (t0 + timedelta(minutes=5)).isoformat(),
        }
    ]
    rc = runner._run_media_pipeline(
        {
            "assignmentId": "local-1",
            "taskVersion": 1,
            "runId": str(uuid4()),
            "streamUrl": "rtsp://cam/stream",
            "runtimeConfig": {"modelsDir": str(models_dir), "stagingDir": str(tmp_path / "stg2")},
        },
        {
            "scenarios": [
                {
                    "taskScenarioId": "bind-01",
                    "scenarioCode": "fire_detect",
                    "inferFps": 1.0,
                    "trackFps": 0.0,
                    "params": {"confidence": 0.5, "holdSeconds": 0, "cooldownSeconds": 0},
                    "hitRule": "BOTTOM_CENTER",
                    "regions": [],
                    "evidence": {"saveRawImage": True, "saveAnnotatedImage": True},
                }
            ]
        },
        stop_event,
        threading.Lock(),
        windows,
        0.2,
    )
    assert rc == 0
    assert calls >= 2


def test_preview_publisher_force_and_clear_frame() -> None:
    writes: list[bytes] = []

    class FakeStdin:
        def write(self, data: bytes) -> int:
            writes.append(data)
            return len(data)

        def flush(self) -> None:
            pass

        def close(self) -> None:
            pass

    class FakeProc:
        def __init__(self) -> None:
            self.stdin = FakeStdin()

        def poll(self) -> None:
            return None

        def terminate(self) -> None:
            pass

        def wait(self, timeout: float | None = None) -> int:
            return 0

        def kill(self) -> None:
            pass

    pub = PreviewPublisher(
        run_id="run-force",
        mode="ALWAYS",
        width=160,
        height=90,
        output_fps=2.0,
        push_base_url="rtsp://127.0.0.1:8554/algo-preview",
        ffmpeg_bin=os.devnull,
        process_factory=lambda _cmd: FakeProc(),
    )
    try:
        frame = np.zeros((90, 160, 3), dtype=np.uint8)
        assert pub.submit(frame) is True
        # Immediate non-forced submit is rate-limited at 2 FPS.
        assert pub.submit(frame) is False
        # Forced inference frame bypasses throttling.
        assert pub.submit(frame, force=True) is True
        time.sleep(0.1)
        assert len(writes) >= 1
        pub.clear_frame()
        time.sleep(0.15)
        before_idle = len(writes)
        time.sleep(0.6)
        assert len(writes) == before_idle
    finally:
        pub.close()


def test_event_engine_brief_absence_preserves_streak_within_max_gap() -> None:
    t0 = datetime(2026, 12, 8, 9, 0, 0, tzinfo=UTC)
    engine = EventEngine(assignment_id="local-2", task_version=1, run_id="run-gap")
    policy = EvidencePolicy(save_raw_image=False, save_annotated_image=False)
    box = BoundingBox(10.0, 10.0, 80.0, 180.0)
    violation = [SubjectJudgment("track:7", "VIOLATION", "HELMET_NOT_WORN", 0.9, box)]

    # Hit at t=0s, miss 1 frame at t=1s (within max_gap=3s), hit at t=2s -> MUST trigger!
    assert (
        engine.process(
            binding_id="b1",
            scenario_code="helmet_missing",
            source_session_id="s1",
            frame_index=1,
            pts_sec=0.0,
            observed_at_utc=t0,
            hold_seconds=2.0,
            cooldown_seconds=5.0,
            model_code="m1",
            model_sha256="a" * 64,
            judgments=violation,
            evidence_policy=policy,
            max_gap_seconds=3.0,
            clear_seconds=3.0,
        )
        == []
    )
    assert (
        engine.process(
            binding_id="b1",
            scenario_code="helmet_missing",
            source_session_id="s1",
            frame_index=2,
            pts_sec=1.0,
            observed_at_utc=t0 + timedelta(seconds=1),
            hold_seconds=2.0,
            cooldown_seconds=5.0,
            model_code="m1",
            model_sha256="a" * 64,
            judgments=[],
            evidence_policy=policy,
            max_gap_seconds=3.0,
            clear_seconds=3.0,
        )
        == []
    )
    fired = engine.process(
        binding_id="b1",
        scenario_code="helmet_missing",
        source_session_id="s1",
        frame_index=3,
        pts_sec=2.0,
        observed_at_utc=t0 + timedelta(seconds=2),
        hold_seconds=2.0,
        cooldown_seconds=5.0,
        model_code="m1",
        model_sha256="a" * 64,
        judgments=violation,
        evidence_policy=policy,
        max_gap_seconds=3.0,
        clear_seconds=3.0,
    )
    assert len(fired) == 1

    # Gap exceeding max_gap_seconds resets the streak for another subject.
    assert (
        engine.process(
            binding_id="b1",
            scenario_code="helmet_missing",
            source_session_id="s1",
            frame_index=4,
            pts_sec=2.0,
            observed_at_utc=t0 + timedelta(seconds=2),
            hold_seconds=2.0,
            cooldown_seconds=5.0,
            model_code="m1",
            model_sha256="a" * 64,
            judgments=[SubjectJudgment("track:8", "VIOLATION", "HELMET_NOT_WORN", 0.9, box)],
            evidence_policy=policy,
            max_gap_seconds=3.0,
            clear_seconds=3.0,
        )
        == []
    )
    assert (
        engine.process(
            binding_id="b1",
            scenario_code="helmet_missing",
            source_session_id="s1",
            frame_index=5,
            pts_sec=6.0,
            observed_at_utc=t0 + timedelta(seconds=6),
            hold_seconds=2.0,
            cooldown_seconds=5.0,
            model_code="m1",
            model_sha256="a" * 64,
            judgments=[],
            evidence_policy=policy,
            max_gap_seconds=3.0,
            clear_seconds=3.0,
        )
        == []
    )
    assert (
        engine.process(
            binding_id="b1",
            scenario_code="helmet_missing",
            source_session_id="s1",
            frame_index=6,
            pts_sec=7.0,
            observed_at_utc=t0 + timedelta(seconds=7),
            hold_seconds=2.0,
            cooldown_seconds=5.0,
            model_code="m1",
            model_sha256="a" * 64,
            judgments=[SubjectJudgment("track:8", "VIOLATION", "HELMET_NOT_WORN", 0.9, box)],
            evidence_policy=policy,
            max_gap_seconds=3.0,
            clear_seconds=3.0,
        )
        == []
    )


def test_merge_fresh_overlays_preserves_multi_fps_bindings_until_ttl() -> None:
    from app.inference.types import DrawPrimitive
    from app.worker.pipeline import merge_fresh_overlays

    helmet_box = DrawPrimitive("bbox", "helmet", (220, 38, 38), BoundingBox(1, 1, 20, 40))
    fire_box = DrawPrimitive("bbox", "fire", (239, 68, 68), BoundingBox(30, 30, 80, 80))
    cache: dict[str, tuple[float, list[DrawPrimitive], float]] = {
        "bind-01": (1.0, [helmet_box], 1.0),
        "bind-02": (0.0, [fire_box], 2.5),
    }

    # At pts=1.5s, both bind-01 (age 0.5s <= 1.0s) and bind-02 (age 1.5s <= 2.5s) remain visible.
    merged = merge_fresh_overlays(cache, 1.5)
    assert [item.label for item in merged] == ["helmet", "fire"]

    # At pts=3.0s, both have exceeded their TTLs and are pruned.
    assert merge_fresh_overlays(cache, 3.0) == []
    assert cache == {}


def test_preview_publisher_stops_frozen_frame_repeat_after_max_repeat_seconds() -> None:
    writes: list[bytes] = []

    class FakeStdin:
        def write(self, data: bytes) -> int:
            writes.append(data)
            return len(data)

        def flush(self) -> None:
            pass

        def close(self) -> None:
            pass

    class FakeProc:
        def __init__(self) -> None:
            self.stdin = FakeStdin()
            self.terminated = False

        def poll(self) -> None:
            return None

        def terminate(self) -> None:
            self.terminated = True

        def wait(self, timeout: float | None = None) -> int:
            return 0

        def kill(self) -> None:
            self.terminated = True

    procs: list[FakeProc] = []

    def factory(_cmd: list[str]) -> FakeProc:
        proc = FakeProc()
        procs.append(proc)
        return proc

    pub = PreviewPublisher(
        run_id="run-stale-ttl",
        mode="ALWAYS",
        width=160,
        height=90,
        output_fps=10.0,
        push_base_url="rtsp://127.0.0.1:8554/algo-preview",
        ffmpeg_bin=os.devnull,
        process_factory=factory,
        max_repeat_seconds=0.15,
    )
    try:
        frame = np.zeros((90, 160, 3), dtype=np.uint8)
        assert pub.submit(frame, force=True) is True
        time.sleep(0.35)
        after_ttl_count = len(writes)
        assert after_ttl_count >= 1
        assert procs and procs[0].terminated is True
        time.sleep(0.25)
        assert len(writes) == after_ttl_count
    finally:
        pub.close()


def test_worker_supervisor_expire_lease_transitions_phase_and_reason(tmp_path: Path) -> None:
    from uuid import uuid4

    from app.core.enums import ReasonCode, RunPhase, RunState
    from app.worker.process_io import ManagedRun
    from app.worker.protocol import StartRunRequest
    from app.worker.supervisor import WorkerSupervisor

    settings = Settings(_env_file=None, work_dir=tmp_path)
    sup = WorkerSupervisor(settings)
    req = StartRunRequest(
        runId=uuid4(),
        agentInstanceId="inst-lease",
        assignmentId="100",
        taskId="100",
        taskVersion=1,
        assignmentEpoch=1,
        sha256="a" * 64,
        spec={"scenarios": [{"taskScenarioId": "bind-01", "scenarioCode": "helmet_missing"}]},
    )
    entry = ManagedRun(
        request=req,
        run_id=str(req.runId),
        stream_url=None,
        windows=[],
        actual_state=RunState.RUNNING,
        phase=RunPhase.OBSERVING.value,
        started_at="2026-12-08T00:00:00Z",
        updated_at="2026-12-08T00:00:00Z",
    )
    sup._expire_lease(entry)
    assert entry.stop_requested is True
    assert entry.actual_state == RunState.STOPPING
    assert entry.phase == RunPhase.LEASE_EXPIRED.value
    assert entry.reason_code == ReasonCode.LEASE_EXPIRED.value
