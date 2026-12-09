from datetime import UTC, datetime
from uuid import uuid4

import numpy as np
import pytest

from app.events.engine import EvidencePolicy, TriggeredEvent
from app.evidence import packager
from app.evidence.packager import EvidencePackager
from app.inference.types import BoundingBox, Detection
from app.worker.event_queue import PendingEventQueue


def _event():
    det = Detection(0, "fire", 0.94, BoundingBox(5, 10, 15, 20), "detector", "a" * 64)
    return TriggeredEvent(
        str(uuid4()),
        "12",
        1,
        str(uuid4()),
        "fire-bind",
        "fire_smoke",
        "label:fire",
        datetime.now(UTC),
        0,
        1,
        "cam",
        "detector",
        "a" * 64,
        0.94,
        "FIRE_DETECTED",
        (),
        EvidencePolicy(save_annotated_image=True),
        (det,),
    )


@pytest.mark.parametrize("process_exit", [False, True])
def test_encoder_failure_keeps_durable_summary_and_original_box(
    tmp_path, monkeypatch, process_exit
):
    e = _event()

    def fail(*args, **kwargs):
        if process_exit:
            raise SystemExit(1)
        raise OSError("fixture encoder error")

    monkeypatch.setattr(packager, "encode_annotated_jpeg", fail)
    args = dict(
        frame_rgb=np.zeros((40, 20, 3), dtype=np.uint8),
        raw_frame_rgb=np.zeros((80, 60, 3), dtype=np.uint8),
    )
    if process_exit:
        with pytest.raises(SystemExit):
            EvidencePackager(tmp_path).stage_event(e, **args)
    else:
        EvidencePackager(tmp_path).stage_event(e, **args)
    queue = PendingEventQueue(tmp_path)
    queue.load_initial()
    (manifest,) = queue.list_pending()
    assert manifest["eventId"] == e.event_id and manifest["images"] == []
    assert manifest["sourceWidth"] == 60 and manifest["sourceHeight"] == 80
    assert manifest["boxes"] == [
        dict(labelCode="fire", confidence=0.94, xyxy=[0.25, 0.25, 0.75, 0.5])
    ]
    assert manifest["imageErrors"]["ANNOTATED_IMAGE"] == (
        "CAPTURE_INTERRUPTED" if process_exit else "IMAGE_CAPTURE_FAILED"
    )
    queue.ack(e.event_id)
    assert EvidencePackager.load_unacked(tmp_path) == []


def test_capture_intent_available_during_slow_jpeg_and_full_queue(tmp_path, monkeypatch):
    from threading import Event

    from app.evidence.capture_worker import CaptureWorker

    started, release = Event(), Event()
    real_encode = packager.encode_annotated_jpeg

    def slow(*args, **kwargs):
        started.set()
        assert release.wait(4)
        return real_encode(*args, **kwargs)

    monkeypatch.setattr(packager, "encode_annotated_jpeg", slow)
    event, second, overflow = _event(), _event(), _event()
    queue = PendingEventQueue(tmp_path)
    capture = CaptureWorker()
    writer = EvidencePackager(tmp_path)

    def submit(e):
        writer.stage_event(
            e,
            frame_rgb=np.zeros((40, 20, 3), dtype=np.uint8),
            capture=capture,
            on_delivery=queue.enqueue,
        )

    try:
        submit(event)
        assert started.wait(2)
        (summary,) = queue.list_pending(include_intents=True)
        assert summary["capturePending"] and summary["reservedImages"]["ANNOTATED_IMAGE"]
        assert not queue.ack(event.event_id)
        assert queue.list_pending() == []
        submit(second)
        submit(overflow)
        (missing,) = queue.list_pending()
        assert missing["eventId"] == overflow.event_id
        assert missing["imageErrors"] == {"ANNOTATED_IMAGE": "EVIDENCE_QUEUE_FULL"}
    finally:
        release.set()
        capture.close()
    final = next(d for d in queue.list_pending() if d["eventId"] == event.event_id)
    assert final["images"][0]["imageId"] == summary["reservedImages"]["ANNOTATED_IMAGE"]


@pytest.mark.parametrize("stable", [False, True])
def test_episode_activates_only_after_staging_with_same_id(stable):
    from app.events.engine import EventEngine
    from app.scenes.base import SubjectJudgment

    base = _event()
    attempts = []

    def stage(candidate):
        attempts.append(candidate)
        return len(attempts) > 1

    engine = EventEngine(base.assignment_id, base.task_version, base.run_id)
    options = dict(
        binding_id=base.binding_id,
        scenario_code=base.scenario_code,
        source_session_id=base.source_session_id,
        observed_at_utc=base.observed_at_utc,
        hold_seconds=0,
        cooldown_seconds=60,
        model_code=base.model_code,
        model_sha256=base.model_sha256,
        evidence_policy=base.evidence_policy,
        on_open=stage,
        judgments=[
            SubjectJudgment(
                base.subject_key,
                "VIOLATION",
                base.reason_code,
                base.confidence,
                base.detections[0].bbox,
                detections=base.detections,
                identity_stable=stable,
            )
        ],
    )
    assert engine.process(frame_index=1, pts_sec=1, **options) == []
    (confirmed,) = engine.process(frame_index=2, pts_sec=2, **options)
    assert attempts[0].event_id == confirmed.event_id
    assert confirmed.detections == base.detections
    assert engine.process(frame_index=3, pts_sec=3, **options) == []
