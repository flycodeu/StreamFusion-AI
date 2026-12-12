"""Worker stdout/stderr stream decoders, heartbeat application, and stall detection."""

from __future__ import annotations

import asyncio
import json
import logging
from collections.abc import Callable, Iterable
from datetime import UTC, datetime
from time import monotonic
from typing import Any

from app.core.enums import (
    ACTIVE_RUN_STATES,
    VALID_WORKER_STATES,
    ReasonCode,
    RunPhase,
    RunState,
    SpecFailureCode,
)
from app.core.time_utils import parse_iso_utc, utc_now_iso
from app.diagnostics.logging import redact
from app.sampling.frame_limit import FramePlan, FrameProgress
from app.worker.process_io import (
    MAX_STDERR_LINE_BYTES,
    MAX_STDERR_LINE_CHARS,
    MAX_STDOUT_LINE_BYTES,
    ManagedRun,
    iter_bounded_lines,
)
from app.worker.protocol import SourceHealth
from app.worker.spec_models import parse_task_spec

LOG = logging.getLogger("streamfusion.worker.supervisor")


def _apply_source_event(entry: ManagedRun, msg: dict[str, Any]) -> None:
    """Only source transitions and decoded frames can change video health."""
    phase = msg.get("phase")
    current = entry.source_health
    if phase == RunPhase.RECONNECTING_SOURCE:
        at = utc_now_iso(parse_iso_utc(msg.get("at", "")))
        retry = current is not None and current.sourceState == "RECONNECTING"
        failed = msg.get("sourceExhausted") is True
        entry.source_health = SourceHealth(
            sourceState="FAILED" if failed else "RECONNECTING",
            reasonCode=current.reasonCode if current and retry else msg.get("sourceReasonCode"),
            changedAt=current.changedAt if current and retry and not failed else at,
            interruptedAt=current.interruptedAt if current and retry else at,
            lastFrameAt=msg.get("lastFrameAt") or (current.lastFrameAt if current else None),
            lastObservedAt=msg.get("lastResultAt") or (current.lastObservedAt if current else None),
        )
        return
    frame = parse_iso_utc(msg.get("lastFrameAt", ""))
    if frame is None:
        if phase == RunPhase.CONNECTING_SOURCE and msg.get("type") == "status":
            entry.source_health = SourceHealth(sourceState="CONNECTING", changedAt=entry.updated_at)
        return
    at = utc_now_iso(frame)
    if current is None or current.sourceState != "HEALTHY":
        interrupted = current.interruptedAt if current else None
        current = SourceHealth(
            sourceState="HEALTHY",
            changedAt=at,
            interruptedAt=interrupted,
            recoveredAt=at if interrupted else None,
            lastObservedAt=current.lastObservedAt if current else None,
        )
        entry.source_health = current
        if interrupted:
            entry.message = None
    previous_frame = parse_iso_utc(current.lastFrameAt or "")
    if previous_frame is None or frame >= previous_frame:
        current.lastFrameAt = at
    observed = parse_iso_utc(msg.get("lastResultAt", ""))
    previous = parse_iso_utc(current.lastObservedAt or "")
    if observed and observed <= frame and (previous is None or observed >= previous):
        current.lastObservedAt = utc_now_iso(observed)


def _apply_frame_progress(entry: ManagedRun, raw: object) -> None:
    """Only store a checkpoint the next worker can apply to this run."""
    try:
        progress = FrameProgress.model_validate(raw)
        previous = entry.frame_progress
        if not progress.advances(previous):
            return
        plan = FramePlan.from_spec(entry.request.spec)
        if plan is None or max(progress.counts.values()) > plan.schedule.observeFrames:
            return
        if previous is None or progress.trigger != previous.trigger:
            if progress.trigger > datetime.now(UTC):
                return
            cycle = plan.cycle(progress.trigger)
            if cycle is None or cycle[0] != progress.trigger:
                return
        # Later checkpoints must have the exact same keys as the first valid one.
        if previous is None:
            scenes = parse_task_spec(entry.request.spec).scenarios
            if progress.counts.keys() != {scene.binding_id(i) for i, scene in enumerate(scenes, 1)}:
                return
    except (ValueError, TypeError, OverflowError):
        LOG.warning("Invalid frame progress runId=%s", entry.run_id)
        return
    entry.frame_progress = progress


def apply_worker_event(
    entry: ManagedRun,
    msg: dict[str, Any],
    *,
    on_event_delivery: Callable[[dict[str, Any]], None],
    closing: bool = False,
) -> None:
    """Apply a structured worker stdout event or heartbeat message to ManagedRun."""
    if entry.stop_requested or closing or entry.stalled:
        return
    if msg.get("type") == "frame_progress":
        _apply_frame_progress(entry, msg.get("progress"))
        return
    if msg.get("type") == "event" and isinstance(msg.get("delivery"), dict):
        on_event_delivery(msg["delivery"])
        entry.last_healthy_mono = monotonic()
        observed = msg["delivery"].get("observedAt")
        if isinstance(observed, str) and observed:
            entry.first_observed_at = entry.first_observed_at or observed[:64]
            entry.last_result_at = observed[:64]
        entry.updated_at = utc_now_iso()
        return

    if entry.phase == RunPhase.RECONNECTING_SOURCE and msg.get("phase") in (
        RunPhase.OBSERVING,
        RunPhase.INFERENCE_ERROR,
    ):
        # A late result from the cancelled session cannot restore the source. Only
        # CONNECTING_SOURCE with a decoded frame starts the next session.
        return
    state_raw = msg.get("state")
    if isinstance(state_raw, str) and state_raw in VALID_WORKER_STATES:
        entry.actual_state = RunState(state_raw)
    phase_raw = msg.get("phase")
    if isinstance(phase_raw, str) and phase_raw:
        entry.phase = phase_raw[:64]
    reason_raw = msg.get("reasonCode")
    if isinstance(reason_raw, str) and reason_raw:
        entry.reason_code = reason_raw[:64]
    message_raw = msg.get("message")
    if isinstance(message_raw, str) and message_raw:
        entry.message = redact(message_raw)[:256]

    now_str = utc_now_iso()
    entry.updated_at = now_str
    _apply_source_event(entry, msg)
    entry.last_healthy_mono = monotonic()
    if isinstance(msg.get("lastHealthyAt"), str):
        entry.last_healthy_at = str(msg["lastHealthyAt"])[:64]
    elif entry.actual_state == RunState.RUNNING:
        entry.last_healthy_at = now_str
    if isinstance(msg.get("lastFrameAt"), str):
        entry.last_frame_at = str(msg["lastFrameAt"])[:64]
    if isinstance(msg.get("lastInferenceAt"), str):
        entry.last_inference_at = str(msg["lastInferenceAt"])[:64]
    if isinstance(msg.get("lastResultAt"), str):
        entry.last_result_at = str(msg["lastResultAt"])[:64]
        entry.first_observed_at = entry.first_observed_at or entry.last_result_at


async def read_stdout_loop(
    entry: ManagedRun,
    stream: asyncio.StreamReader | None,
    *,
    on_message: Callable[[ManagedRun, dict[str, Any]], None],
) -> None:
    if stream is None:
        return
    async for line in iter_bounded_lines(stream, max_line_bytes=MAX_STDOUT_LINE_BYTES):
        text = line.strip()
        if not text:
            continue
        try:
            msg = json.loads(text)
        except ValueError:
            continue
        if isinstance(msg, dict):
            on_message(entry, msg)


async def read_stderr_loop(entry: ManagedRun, stream: asyncio.StreamReader | None) -> None:
    if stream is None:
        return
    async for raw_line in iter_bounded_lines(stream, max_line_bytes=MAX_STDERR_LINE_BYTES):
        line = redact(raw_line.strip())[:MAX_STDERR_LINE_CHARS]
        if line:
            entry.stderr_lines.append(line)


def collect_stalled_runs(
    entries: Iterable[ManagedRun],
    *,
    timeout_seconds: float,
    now_mono: float,
) -> list[tuple[ManagedRun, asyncio.subprocess.Process]]:
    """Mark overdue active runs as STALLED and return their live child processes."""
    stalled: list[tuple[ManagedRun, asyncio.subprocess.Process]] = []
    for entry in entries:
        if (
            entry.stop_requested
            or entry.stalled
            or entry.process is None
            or entry.process.returncode is not None
            or entry.actual_state not in ACTIVE_RUN_STATES
        ):
            continue
        if now_mono - entry.last_healthy_mono > timeout_seconds:
            entry.stalled = True
            entry.phase = RunPhase.STALLED.value
            entry.updated_at = utc_now_iso()
            LOG.warning(
                "Worker stalled past timeout taskId=%s runId=%s pid=%s lastHealthyAt=%s",
                entry.request.taskId,
                entry.run_id,
                entry.process.pid,
                entry.last_healthy_at or "-",
            )
            stalled.append((entry, entry.process))
    return stalled


def classify_worker_exit(
    entry: ManagedRun,
    *,
    returncode: int,
    bootstrap_ok: bool,
    closing: bool,
    restart_window_seconds: float,
    max_restarts: int,
    backoff_base: float,
    now_mono: float,
    process_attempt: int | None = None,
) -> float | None:
    """Classify worker exit into terminal transition or return restart backoff seconds."""
    if entry.stop_requested or closing:
        entry.transition(RunState.STOPPED, RunPhase.STOPPED, message=None)
        LOG.info(
            "Worker stopped cleanly taskId=%s runId=%s exitCode=%s signal=%s",
            entry.request.taskId,
            entry.run_id,
            entry.exit_code,
            entry.signal_name or "-",
        )
        return None

    if returncode == 0 and entry.phase == RunPhase.EOF_COMPLETED:
        entry.transition(
            RunState.STOPPED,
            RunPhase.COMPLETED,
            reason_code=None,
            message="视频文件分析完成",
        )
        LOG.info("Worker completed file taskId=%s runId=%s", entry.request.taskId, entry.run_id)
        return None

    stderr_summary = entry.stderr_tail().replace("\n", " | ")[:256]
    LOG.warning(
        "Worker exited unexpectedly taskId=%s runId=%s exitCode=%s signal=%s "
        "phase=%s lastHealthyAt=%s stderr=%s",
        entry.request.taskId,
        entry.run_id,
        entry.exit_code,
        entry.signal_name or "-",
        entry.phase,
        entry.last_healthy_at or "-",
        stderr_summary or "-",
    )

    if not bootstrap_ok:
        entry.transition(
            RunState.FAILED,
            RunPhase.BOOTSTRAP_TIMEOUT,
            reason_code=ReasonCode.WORKER_CRASHED,
            message=stderr_summary or "worker failed to read bootstrap payload",
        )
        return None

    if returncode == 2 and process_attempt is None:
        valid_spec_codes = {item.value for item in SpecFailureCode}
        next_phase = (
            entry.phase if entry.phase in valid_spec_codes else SpecFailureCode.INVALID_SPEC.value
        )
        next_reason = (
            entry.reason_code
            if entry.reason_code in valid_spec_codes
            else SpecFailureCode.INVALID_SPEC.value
        )
        entry.transition(
            RunState.FAILED,
            next_phase,
            reason_code=next_reason,
            message=entry.message or stderr_summary or "worker rejected task spec",
        )
        return None

    while (
        entry.restart_timestamps and now_mono - entry.restart_timestamps[0] > restart_window_seconds
    ):
        entry.restart_timestamps.popleft()

    attempt = process_attempt if process_attempt is not None else len(entry.restart_timestamps) + 1
    if attempt > max_restarts:
        circuit_reason = (
            ReasonCode.INFERENCE_ERROR
            if entry.reason_code == ReasonCode.INFERENCE_ERROR
            else (ReasonCode.WORKER_STALLED if entry.stalled else ReasonCode.WORKER_CRASHED)
        )
        entry.transition(
            RunState.FAILED,
            RunPhase.CIRCUIT_OPEN,
            reason_code=circuit_reason,
            message=(
                entry.message or stderr_summary or f"worker exceeded max restarts ({max_restarts})"
            ),
        )
        LOG.error(
            "Worker circuit breaker opened taskId=%s runId=%s reasonCode=%s restarts=%d",
            entry.request.taskId,
            entry.run_id,
            entry.reason_code,
            entry.restart_count,
        )
        return None

    if process_attempt is None:
        entry.restart_timestamps.append(now_mono)
    entry.restart_count += 1
    entry.transition(RunState.RECONNECTING, RunPhase.BACKOFF)
    delay = float(backoff_base) * float(2 ** (attempt - 1))
    return min(10.0, delay)
