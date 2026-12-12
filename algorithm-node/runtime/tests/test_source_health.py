"""Exercise live input state through the real decoder, worker and supervisor messages."""

from __future__ import annotations

import threading
from collections.abc import Iterator
from datetime import UTC, datetime, timedelta
from pathlib import Path
from types import SimpleNamespace
from typing import Any
from unittest.mock import Mock
from uuid import uuid4

import pytest

from app.core.enums import RunPhase, RunState
from app.core.time_utils import utc_now_iso
from app.decoding.decoder import DecodedFrame
from app.sources.media import MediaSourceError, PyAvMediaSource
from app.worker.event_codec import apply_worker_event
from app.worker.model_pool import ModelPool
from app.worker.pipeline import run_media_pipeline
from app.worker.process_io import ManagedRun
from app.worker.protocol import StartRunRequest
from tests.test_shared_inference import DIGEST, RGB, Detector, _install, _windows

URL = "rtsp://example.invalid/camera"


def _entry() -> ManagedRun:
    req = StartRunRequest(
        runId=uuid4(),
        agentInstanceId="agent",
        assignmentId="101",
        taskId="100",
        taskVersion=1,
        assignmentEpoch=1,
        sha256=DIGEST,
        spec={},
    )
    return ManagedRun(
        req, str(req.runId), URL, [], RunState.CONNECTING, "SPAWNED", utc_now_iso(), utc_now_iso()
    )


def _send(entry: ManagedRun, **msg: Any) -> None:
    apply_worker_event(entry, msg, on_event_delivery=lambda delivery: None)


def test_source_transition_is_distinct_from_observation_and_process_backoff() -> None:
    entry = _entry()
    _send(entry, type="status", phase="CONNECTING_SOURCE")
    health = entry.to_status().sourceHealth
    assert health and health.sourceState == "CONNECTING"
    first = "2026-12-12T03:00:00Z"
    second = "2026-12-12T03:00:02Z"
    _send(entry, type="heartbeat", phase="IDLE_WINDOW", lastFrameAt=first)
    _send(entry, type="heartbeat", phase="IDLE_WINDOW", lastFrameAt=second)
    health = entry.to_status().sourceHealth
    assert health and health.sourceState == "HEALTHY"
    assert health.changedAt == first and health.lastFrameAt == second
    assert health.lastObservedAt is None and health.recoveredAt is None
    _send(entry, type="status", phase="INFERENCE_ERROR", reasonCode="INFERENCE_ERROR")
    assert entry.to_status().sourceHealth == health
    entry.transition(RunState.RECONNECTING, RunPhase.BACKOFF)
    unknown = entry.to_status().sourceHealth
    assert unknown and unknown.sourceState == "UNKNOWN" and unknown.interruptedAt is None


def _pipeline(
    path: Path,
    entry: ManagedRun,
    stop: threading.Event,
    patch: pytest.MonkeyPatch,
    detector: Detector,
    pool: ModelPool | None = None,
) -> int:
    _install(path)
    patch.setattr("app.inference.backends.onnx.OnnxDetectorBackend", lambda *a, **k: detector)
    return run_media_pipeline(
        {
            "assignmentId": entry.request.assignmentId,
            "taskVersion": 1,
            "runId": entry.run_id,
            "streamUrl": URL,
            "runtimeConfig": {
                "modelsDir": str(path),
                "stagingDir": str(path / "stage"),
                "pinnedModels": {"fire": DIGEST},
            },
        },
        {"scenarios": [{"taskScenarioId": "one", "scenarioCode": "fire_detect"}]},
        stop,
        threading.Lock(),
        list(_windows()),
        30.0,  # Changes must be visible without waiting for the next heartbeat.
        emit_fn=lambda msg: _send(entry, **msg),
        model_pool=pool,
    )


def test_shared_reconnect_first_frame_and_first_success_are_separate(
    tmp_path: Path, monkeypatch: pytest.MonkeyPatch
) -> None:
    entry, stop, pool = _entry(), threading.Event(), ModelPool()
    monkeypatch.setattr(stop, "wait", lambda delay: False)
    backend = Detector()
    seen: list[str] = []
    sessions = 0

    class Source:
        def __init__(self, url: str) -> None:
            nonlocal sessions
            sessions += 1
            if sessions > 1:
                _send(
                    entry,
                    type="status",
                    phase="OBSERVING",
                    state="RUNNING",
                    lastFrameAt=entry.first_observed_at,
                    lastResultAt=entry.first_observed_at,
                )
                snapshot = entry.to_status().sourceHealth
                assert snapshot and snapshot.sourceState == "RECONNECTING"
                assert entry.actual_state == RunState.RECONNECTING
                assert snapshot.interruptedAt and snapshot.reasonCode == "SOURCE_DISCONNECTED"
                seen.append(snapshot.interruptedAt)

        def open_session(self) -> Iterator[DecodedFrame]:
            if sessions == 2:
                raise MediaSourceError("not available", reason="SOURCE_OPEN_FAILED")
            # Windows may return the same clock tick across the stubbed retry delays.
            captured = datetime.now(UTC) - timedelta(seconds=1 if sessions == 1 else 0)
            if sessions == 3:
                backend.block.clear()
            yield DecodedFrame.from_rgb(
                source_session_id=str(sessions),
                frame_index=0,
                pts_sec=0,
                captured_at_utc=captured,
                rgb=RGB,
            )
            if sessions == 3:
                health = entry.to_status().sourceHealth
                assert health and health.sourceState == "HEALTHY"
                assert health.lastFrameAt == health.recoveredAt == utc_now_iso(captured)
                assert health.interruptedAt == seen[0] == seen[1]
                assert health.lastObservedAt == entry.first_observed_at != health.recoveredAt
                assert health.reasonCode is None
                backend.block.set()
            assert pool.drain(entry.run_id, cancel=False, timeout=3)
            assert entry.source_health and entry.source_health.lastObservedAt == utc_now_iso(
                captured
            )
            if sessions == 1:
                raise MediaSourceError("gone")
            stop.set()

        def close(self) -> None:
            pass

    monkeypatch.setattr("app.sources.media.PyAvMediaSource", Source)
    try:
        assert _pipeline(tmp_path, entry, stop, monkeypatch, backend, pool) == 0
        assert backend.load_count == 1 and backend.indices == [0, 0]
    finally:
        backend.block.set()
        pool.close()


def test_failed_probe_uses_existing_five_retries_and_preserves_fault(
    tmp_path: Path, monkeypatch: pytest.MonkeyPatch
) -> None:
    entry, stop = _entry(), threading.Event()
    delays: list[float] = []
    monkeypatch.setattr(stop, "wait", delays.append)
    opened = Mock(side_effect=ValueError("unsupported streams"))
    monkeypatch.setattr("av.open", opened)
    assert _pipeline(tmp_path, entry, stop, monkeypatch, Detector()) == 1
    assert len(delays) == 5 and opened.call_count == 6
    for actual, expected in zip(delays, (0.5, 1, 2, 4, 8), strict=True):
        assert 0.9 * expected <= actual <= expected
    options = [call.kwargs["options"] for call in opened.call_args_list]
    assert options[0]["analyzeduration"] == "300000" and options[0]["probesize"] == "262144"
    assert "fflags" not in options[0]
    assert all(opt["fflags"] == "nobuffer" for opt in options[1:])
    assert all("analyzeduration" not in opt for opt in options[1:])
    assert all(opt["rtsp_transport"] == "tcp" for opt in options)
    health = entry.to_status().sourceHealth
    assert health and health.sourceState == "FAILED" and health.reasonCode == "SOURCE_OPEN_FAILED"
    assert health.interruptedAt and not health.lastFrameAt and not health.lastObservedAt


def test_missing_publisher_keeps_fast_probe_for_return(monkeypatch: pytest.MonkeyPatch) -> None:
    monkeypatch.setattr("av.open", Mock(side_effect=ConnectionRefusedError(URL)))
    with pytest.raises(MediaSourceError) as fault:
        list(PyAvMediaSource(URL).open_session())
    assert fault.value.reason == "SOURCE_OPEN_FAILED"
    assert not fault.value.retry_standard
    assert URL not in str(fault.value)


@pytest.mark.parametrize(
    ("error", "reason"),
    [(TimeoutError(), "SOURCE_NO_PACKET"), (ValueError(), "SOURCE_DECODE_FAILED")],
)
def test_no_packets_and_decode_errors_have_distinct_causes(
    monkeypatch: pytest.MonkeyPatch, error: Exception, reason: str
) -> None:
    stream = Mock(time_base=1 / 90000, average_rate=15)
    container = Mock()
    container.streams.video = [stream]
    if isinstance(error, TimeoutError):
        container.demux.side_effect = error
    else:
        container.demux.return_value = [SimpleNamespace(dts=1)]
        stream.decode.side_effect = error
    monkeypatch.setattr("av.open", Mock(return_value=container))
    with pytest.raises(MediaSourceError) as fault:
        list(PyAvMediaSource(URL).open_session())
    assert fault.value.reason == reason
    assert fault.value.retry_standard is isinstance(error, ValueError)


@pytest.mark.parametrize(("fast", "threads"), [(True, "SLICE"), (False, "AUTO")])
def test_packets_without_a_decoded_frame_time_out(
    monkeypatch: pytest.MonkeyPatch, fast: bool, threads: str
) -> None:
    stream = Mock(time_base=1 / 90000, average_rate=15)
    stream.decode.return_value = []
    demux = Mock()
    demux.streams.video = [stream]
    demux.demux.return_value = [SimpleNamespace(dts=1)]
    monkeypatch.setattr("av.open", Mock(return_value=demux))
    monkeypatch.setattr("app.sources.media.monotonic", Mock(side_effect=[0.0, 9.0]))
    source = PyAvMediaSource(URL, fast_rtsp=fast)
    with pytest.raises(MediaSourceError) as failure:
        list(source.open_session())
    assert stream.thread_type == threads
    assert failure.value.reason == "SOURCE_NO_FRAME"
    assert failure.value.retry_standard is fast
    demux.close.assert_called_once()
