"""Authorized clip boundaries, real H.264 duration and crash-safe delivery."""

from __future__ import annotations

import hashlib
import json
from dataclasses import replace
from datetime import UTC, datetime, timedelta
from pathlib import Path
from threading import Event
from typing import Any
from uuid import uuid4

import av
import numpy as np
import pytest

from app.decoding.decoder import DecodedFrame
from app.events.engine import EvidencePolicy, TriggeredEvent
from app.evidence.capture_worker import CaptureWorker
from app.evidence.packager import EvidencePackager
from app.evidence.recorder import AlarmRecorder
from app.evidence.video_files import clip_path

RGB = np.zeros((48, 64, 3), dtype=np.uint8)


def alarm(at: datetime, *, pre: int = 1, post: int = 1) -> TriggeredEvent:
    return TriggeredEvent(
        event_id=str(uuid4()),
        assignment_id="123",
        task_version=1,
        run_id=str(uuid4()),
        binding_id="b1",
        scenario_code="fire_smoke",
        subject_key="one",
        observed_at_utc=at,
        pts_sec=1,
        frame_index=1,
        source_session_id="live",
        model_code="fire",
        model_sha256="a" * 64,
        confidence=0.8,
        reason_code="ALARM",
        overlays=(),
        evidence_policy=EvidencePolicy(False, False, pre, post, True),
    )


def frame(at: datetime, offset: float) -> DecodedFrame:
    return DecodedFrame.from_rgb(
        source_session_id="live",
        frame_index=round(10 + offset * 10),
        pts_sec=1 + offset,
        captured_at_utc=at + timedelta(seconds=offset),
        rgb=RGB,
    )


@pytest.mark.parametrize(
    ("step", "window", "post_ms"), [(1, 4, 1000), (0.5, 4, 1000), (0.5, 0.7, 700)]
)
def test_quota_stops_capture_at_post_or_grant_and_actual_duration_matches(
    tmp_path: Path, step: float, window: float, post_ms: int
) -> None:
    at = datetime.now(UTC)
    grant = at - timedelta(seconds=2), at + timedelta(seconds=window)
    recorder = AlarmRecorder(2)
    packager = EvidencePackager(tmp_path, recorder=recorder)
    reports: list[dict[str, Any]] = []
    first = alarm(at)
    try:
        for t in np.arange(-1, 0.01, step):
            recorder.feed(frame(at, t), grant)
        for event in (first, replace(first, event_id=str(uuid4()))):
            packager.stage_event(event, frame_rgb=RGB, on_delivery=reports.append)
        assert all(report.get("videoPending") for report in reports)
        for t in np.arange(step, 1.01, step):
            recorder.feed(frame(at, t), grant, quota_reached=True)
        # No RGB conversion or buffering once post-roll is complete.
        unavailable = DecodedFrame("live", 120, 2, at + timedelta(seconds=2), 64, 48)
        recorder.feed(unavailable, grant, quota_reached=True)
    finally:
        recorder.close()
        packager.close()

    finals = [report for report in reports if "video" in report]
    assert len(finals) == 2
    for report in finals:
        clip = report["video"]
        assert clip["state"] == ("READY" if post_ms == 1000 else "PARTIAL")
        assert (clip["preMs"], clip["postMs"]) == (1000, post_ms)
        path = Path(clip["path"])
        assert hashlib.sha256(path.read_bytes()).hexdigest() == clip["sha256"]
        with av.open(str(path)) as media:
            assert media.duration == (1000 + post_ms) * 1000
            assert media.streams.video[0].codec_context.name == "h264"
            assert len(list(media.decode(video=0))) == int(2 / step)
        unrelated = path.with_name("other.mp4")
        unrelated.write_bytes(b"unmanaged")
        EvidencePackager.mark_acked(tmp_path, report["eventId"])
        assert not path.exists()
        assert unrelated.read_bytes() == b"unmanaged"


def test_pre_only_clip_survives_slow_image_and_quota_boundary(
    tmp_path: Path, monkeypatch: pytest.MonkeyPatch
) -> None:
    at = datetime.now(UTC)
    grant = at - timedelta(seconds=2), at + timedelta(seconds=4)
    event = alarm(at, post=0)
    event = replace(event, evidence_policy=replace(event.evidence_policy, save_raw_image=True))
    capture = CaptureWorker()
    recorder = AlarmRecorder(1)
    packager = EvidencePackager(tmp_path, recorder=recorder)
    resume = Event()
    reports: list[dict[str, Any]] = []

    def slow_image(_: object) -> bytes:
        assert resume.wait(timeout=3)
        return b"jpeg"

    monkeypatch.setattr("app.evidence.packager.encode_rgb_jpeg", slow_image)
    try:
        for t in (-1.0, -0.5, 0.0):
            recorder.feed(frame(at, t), grant)
        packager.stage_event(event, frame_rgb=RGB, capture=capture, on_delivery=reports.append)
        recorder.feed(frame(at, 0.1), grant, quota_reached=True)
    finally:
        recorder.close()
        resume.set()
        capture.close()
        packager.close()
    assert len(reports) == 3
    assert reports[0]["capturePending"] and reports[1]["videoPending"]
    assert reports[2]["images"] and reports[2]["video"]["state"] == "READY"
    assert reports[2]["video"]["preMs"] == 1000


def test_no_grant_or_recognition_never_records(tmp_path: Path) -> None:
    packager = EvidencePackager(tmp_path)
    event = alarm(datetime.now(UTC))
    for item in (
        replace(event, evidence_policy=replace(event.evidence_policy, recording_authorized=False)),
        replace(event, result_kind="RECOGNITION", event_id=str(uuid4())),
    ):
        delivery = packager.stage_event(item, frame_rgb=RGB)
        assert "videoPending" not in delivery and "video" not in delivery


def test_late_request_cannot_borrow_another_grant_even_in_same_session(tmp_path: Path) -> None:
    at = datetime.now(UTC)
    recorder = AlarmRecorder(2)
    packager = EvidencePackager(tmp_path, recorder=recorder)
    reports: list[dict[str, Any]] = []
    try:
        grant = at + timedelta(milliseconds=50), at + timedelta(seconds=3)
        recorder.feed(frame(at, 0.1), grant)
        packager.stage_event(alarm(at), frame_rgb=RGB, on_delivery=reports.append)
        recorder.feed(frame(at, 1), grant)
    finally:
        recorder.close()
    assert reports[-1]["video"]["state"] == "MISSING"
    assert not list(tmp_path.rglob("*.mp4"))


def test_crash_recovery_removes_only_reserved_clip_and_is_idempotent(tmp_path: Path) -> None:
    manifest = tmp_path / "run" / "event" / "delivery.json"
    manifest.parent.mkdir(parents=True)
    manifest.write_text(json.dumps({"eventId": "event", "videoPending": True}))
    clip_path(manifest).write_bytes(b"interrupted")
    other = manifest.with_name("other.mp4")
    other.write_bytes(b"private")
    EvidencePackager.recover_intents(tmp_path, "run")
    recovered = json.loads(manifest.read_bytes())
    assert recovered["video"]["errorCode"] == "VIDEO_INTERRUPTED"
    assert "videoPending" not in recovered and not clip_path(manifest).exists()
    EvidencePackager.recover_intents(tmp_path)
    assert json.loads(manifest.read_bytes()) == recovered
    assert other.exists()


def test_pressure_finishes_partial_instead_of_losing_trigger(
    tmp_path: Path, monkeypatch: pytest.MonkeyPatch
) -> None:
    monkeypatch.setattr("app.evidence.recorder.MAX_CLIP_BYTES", 1500)
    at = datetime.now(UTC)
    grant = at - timedelta(seconds=2), at + timedelta(seconds=10)
    recorder = AlarmRecorder(0)
    packager = EvidencePackager(tmp_path, recorder=recorder)
    reports: list[dict[str, Any]] = []
    try:
        recorder.feed(frame(at, 0), grant)
        packager.stage_event(alarm(at, pre=0, post=5), frame_rgb=RGB, on_delivery=reports.append)
        for t in (0.5, 1, 1.5, 2):
            recorder.feed(frame(at, t), grant, quota_reached=True)
    finally:
        recorder.close()
    assert reports[-1]["video"]["state"] == "PARTIAL"
    assert 0 < reports[-1]["video"]["postMs"] <= 1500


def test_disk_quota_failure_persists_gap_and_has_no_orphan(
    tmp_path: Path, monkeypatch: pytest.MonkeyPatch
) -> None:
    monkeypatch.setattr("app.evidence.recorder.encode_clip", lambda *_: b"x" * (2 * 1024 * 1024))
    at = datetime.now(UTC)
    grant = at - timedelta(seconds=2), at + timedelta(seconds=10)
    recorder = AlarmRecorder(1)
    packager = EvidencePackager(tmp_path, recorder=recorder, max_bytes=1024 * 1024)
    reports: list[dict[str, Any]] = []
    try:
        recorder.feed(frame(at, 0), grant)
        packager.stage_event(alarm(at), frame_rgb=RGB, on_delivery=reports.append)
        recorder.feed(frame(at, 1), grant)
    finally:
        recorder.close()
    assert reports[-1]["video"]["errorCode"] == "VIDEO_STAGING_FAILED"
    assert EvidencePackager.load_unacked(tmp_path) == [reports[-1]]
    assert not list(tmp_path.rglob("*.mp4"))


def test_late_encoder_cannot_recreate_acked_event(
    tmp_path: Path, monkeypatch: pytest.MonkeyPatch
) -> None:
    at = datetime.now(UTC)
    grant = at - timedelta(seconds=2), at + timedelta(seconds=3)
    recorder = AlarmRecorder(1)
    packager = EvidencePackager(tmp_path, recorder=recorder)
    jobs: list[Any] = []

    def defer(job: Any) -> bool:
        jobs.append(job)
        return True

    monkeypatch.setattr(recorder._encoder, "submit", defer)
    event = alarm(at)
    reports: list[dict[str, Any]] = []
    try:
        recorder.feed(frame(at, 0), grant)
        packager.stage_event(event, frame_rgb=RGB, on_delivery=reports.append)
        recorder.feed(frame(at, 1), grant)
    finally:
        recorder.close()
    assert len(jobs) == 1
    EvidencePackager.recover_intents(tmp_path, event.run_id)
    EvidencePackager.mark_acked(tmp_path, event.event_id)
    jobs[0]()
    assert len(reports) == 1
    assert not (tmp_path / event.run_id).exists()
