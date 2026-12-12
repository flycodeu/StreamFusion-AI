"""Subprocess isolation, bounded stdio readers, and graceful termination helpers."""

from __future__ import annotations

import asyncio
import json
import os
import signal
import sys
from collections import deque
from dataclasses import dataclass, field
from pathlib import Path
from time import monotonic
from typing import Any

from app.config.profile import PROJECT_DIR
from app.config.settings import Settings
from app.core.enums import TERMINAL_RUN_STATES, RunPhase, RunState
from app.core.time_utils import utc_now_iso
from app.sampling.frame_limit import FrameProgress
from app.worker.protocol import ObservationWindow, RunStatus, SourceHealth, StartRunRequest

_UNSET: Any = object()

MAX_STDERR_LINES = 32
MAX_STDERR_LINE_CHARS = 256
MAX_STDERR_TAIL_CHARS = 1024
MAX_STDOUT_LINE_BYTES = 65536
MAX_STDERR_LINE_BYTES = 65536
MAX_CONTROL_LINE_BYTES = 512 * 1024
INFERENCE_STALLED_EXIT = 70

WORKER_ENV_ALLOWLIST: frozenset[str] = frozenset(
    {
        "PATH",
        "PATHEXT",
        "SYSTEMROOT",
        "COMSPEC",
        "WINDIR",
        "TEMP",
        "TMP",
        "HOME",
        "USERPROFILE",
        "LOCALAPPDATA",
        "APPDATA",
        "PROGRAMFILES",
        "PROGRAMFILES(X86)",
        "LANG",
        "LC_ALL",
        "LC_CTYPE",
        "LD_LIBRARY_PATH",
        "CUDA_VISIBLE_DEVICES",
        "NVIDIA_VISIBLE_DEVICES",
        "VIRTUAL_ENV",
        "CONDA_PREFIX",
    }
)


def signal_name(returncode: int | None) -> str | None:
    if returncode is None or returncode >= 0:
        return None
    signum = -returncode
    try:
        return signal.Signals(signum).name
    except ValueError:
        return f"SIG{signum}"


def worker_env() -> dict[str, str]:
    """Allowlisted child environment so host/agent/control secrets never leak to workers."""
    env: dict[str, str] = {k: v for k, v in os.environ.items() if k.upper() in WORKER_ENV_ALLOWLIST}
    existing_py = env.get("PYTHONPATH", "")
    project_str = str(Path(PROJECT_DIR).resolve())
    env["PYTHONPATH"] = f"{project_str}{os.pathsep}{existing_py}" if existing_py else project_str
    env["PYTHONUNBUFFERED"] = "1"
    env["PYTHONUTF8"] = "1"
    env["PYTHONIOENCODING"] = "utf-8"
    return env


def default_command_factory(_request: StartRunRequest) -> list[str]:
    return [sys.executable, "-m", "app.worker.runner"]


@dataclass
class ManagedRun:
    request: StartRunRequest
    run_id: str
    stream_url: str | None
    windows: list[ObservationWindow]
    actual_state: RunState
    phase: str
    started_at: str
    updated_at: str
    last_healthy_at: str | None = None
    last_healthy_mono: float = field(default_factory=monotonic)
    last_frame_at: str | None = None
    last_inference_at: str | None = None
    first_observed_at: str | None = None
    last_result_at: str | None = None
    source_health: SourceHealth | None = None
    pid: int | None = None
    restart_count: int = 0
    frame_progress: FrameProgress | None = None
    restart_timestamps: deque[float] = field(default_factory=deque)
    exit_code: int | None = None
    signal_name: str | None = None
    stderr_lines: deque[str] = field(default_factory=lambda: deque(maxlen=MAX_STDERR_LINES))
    reason_code: str | None = None
    message: str | None = None
    stop_requested: bool = False
    handover: bool = False
    stalled: bool = False
    process: asyncio.subprocess.Process | None = None
    runner_task: asyncio.Task[None] | None = None
    stdout_task: asyncio.Task[None] | None = None
    stderr_task: asyncio.Task[None] | None = None
    stop_event: asyncio.Event = field(default_factory=asyncio.Event)
    lease_timer: asyncio.TimerHandle | None = None
    generation: str | None = None
    session_id: str | None = None
    pinned_models: dict[str, str] = field(default_factory=dict)
    pinned_model_signatures: dict[str, str] = field(default_factory=dict)
    pending_controls: dict[str, tuple[str, asyncio.Future[bool]]] = field(default_factory=dict)
    preview_viewers: dict[str, asyncio.TimerHandle] = field(default_factory=dict)
    preview_push_base_url: str | None = None
    preview_ffmpeg_bin: str | None = None

    def transition(
        self,
        state: RunState,
        phase: RunPhase | str,
        *,
        reason_code: str | None = _UNSET,
        message: str | None = _UNSET,
    ) -> None:
        self.actual_state = state
        self.phase = str(phase)[:64]
        if reason_code is not _UNSET:
            self.reason_code = reason_code[:64] if isinstance(reason_code, str) else reason_code
        if message is not _UNSET:
            self.message = message[:256] if isinstance(message, str) else message
        self.updated_at = utc_now_iso()
        if phase == RunPhase.BACKOFF and self.source_health is not None:
            # A process restart alone provides no indication that the camera disconnected.
            if self.source_health.sourceState != "FAILED":
                self.source_health = SourceHealth(sourceState="UNKNOWN", changedAt=self.updated_at)

    def stderr_tail(self) -> str:
        joined = "\n".join(self.stderr_lines)
        if len(joined) > MAX_STDERR_TAIL_CHARS:
            return joined[-MAX_STDERR_TAIL_CHARS:]
        return joined

    def to_status(self) -> RunStatus:
        return RunStatus(
            runId=self.run_id,
            agentInstanceId=self.request.agentInstanceId,
            assignmentId=self.request.assignmentId,
            taskId=self.request.taskId,
            taskVersion=self.request.taskVersion,
            assignmentEpoch=self.request.assignmentEpoch,
            sha256=self.request.sha256,
            actualState=self.actual_state,
            phase=self.phase,
            pid=self.pid,
            startedAt=self.started_at,
            updatedAt=self.updated_at,
            lastHealthyAt=self.last_healthy_at,
            lastFrameAt=self.last_frame_at,
            lastInferenceAt=self.last_inference_at,
            firstObservedAt=self.first_observed_at,
            lastResultAt=self.last_result_at,
            sourceHealth=self.source_health,
            restartCount=self.restart_count,
            exitCode=self.exit_code,
            signal=self.signal_name,
            stderrTail=self.stderr_tail(),
            reasonCode=self.reason_code,
            message=self.message,
        )


async def iter_bounded_lines(
    stream: asyncio.StreamReader,
    *,
    max_line_bytes: int,
) -> Any:
    """Yield complete UTF-8 lines up to max_line_bytes, discarding overlong lines cleanly."""
    buf = bytearray()
    discarding = False
    while True:
        chunk = await stream.read(4096)
        if not chunk:
            if buf and not discarding:
                yield bytes(buf).decode("utf-8", errors="replace")
            break
        start = 0
        while start < len(chunk):
            nl = chunk.find(b"\n", start)
            if discarding:
                if nl == -1:
                    break
                discarding = False
                start = nl + 1
                continue
            end = len(chunk) if nl == -1 else nl
            if len(buf) + (end - start) > max_line_bytes:
                buf.clear()
                if nl == -1:
                    discarding = True
                    break
                start = nl + 1
                continue
            buf.extend(chunk[start:end])
            if nl == -1:
                break
            yield bytes(buf).decode("utf-8", errors="replace")
            buf.clear()
            start = nl + 1


async def send_stdin_command(
    proc: asyncio.subprocess.Process | None,
    payload: dict[str, Any],
) -> bool:
    if proc is None or proc.returncode is not None or proc.stdin is None:
        return False
    line = (json.dumps(payload, ensure_ascii=False) + "\n").encode("utf-8")
    if len(line) > MAX_CONTROL_LINE_BYTES:
        return False
    try:
        proc.stdin.write(line)
        await asyncio.wait_for(proc.stdin.drain(), timeout=2.0)
    except (BrokenPipeError, ConnectionResetError, OSError, TimeoutError):
        return False
    return True


async def terminate_process(
    proc: asyncio.subprocess.Process,
    *,
    grace_seconds: float,
) -> None:
    if proc.returncode is not None:
        return
    if proc.stdin is not None and not proc.stdin.is_closing():
        try:
            proc.stdin.write(b'{"type":"stop"}\n')
            await asyncio.wait_for(proc.stdin.drain(), timeout=0.3)
        except (BrokenPipeError, ConnectionResetError, OSError, TimeoutError):
            pass
    try:
        proc.terminate()
    except OSError:
        if proc.returncode is not None:
            return
    try:
        await asyncio.wait_for(proc.wait(), timeout=grace_seconds)
    except TimeoutError:
        if proc.returncode is None:
            try:
                proc.kill()
            except OSError:
                if proc.returncode is not None:
                    return
            try:
                await asyncio.wait_for(proc.wait(), timeout=2.0)
            except TimeoutError:
                pass


def bootstrap_payload(entry: ManagedRun, settings: Settings) -> dict[str, Any]:
    return {
        "runId": entry.run_id,
        "taskId": entry.request.taskId,
        "assignmentId": entry.request.assignmentId,
        "taskVersion": entry.request.taskVersion,
        "assignmentEpoch": entry.request.assignmentEpoch,
        "spec": entry.request.spec,
        "streamUrl": entry.stream_url,
        "windows": [w.model_dump() for w in entry.windows],
        "heartbeatSeconds": settings.worker_heartbeat_seconds,
        "frameProgress": entry.frame_progress.model_dump(mode="json")
        if entry.frame_progress
        else None,
        "runtimeConfig": {
            "pinnedModels": entry.pinned_models,
            "pinnedModelSignatures": entry.pinned_model_signatures,
            "stallTimeoutSeconds": settings.stall_timeout_seconds,
            "modelsDir": str(settings.effective_models_dir()),
            "stagingDir": str(settings.effective_staging_dir()),
            "previewPushBaseUrl": entry.preview_push_base_url,
            "ffmpegBin": entry.preview_ffmpeg_bin,
            "evidenceMaxBytes": settings.evidence_max_bytes,
            "inferenceDevice": settings.inference_device,
            "onnxIntraThreads": settings.onnx_intra_threads,
            "onnxInterThreads": settings.onnx_inter_threads,
            "pluginDefaults": {
                "helmet_missing": {
                    "inferMissingFromPerson": settings.helmet_infer_missing_from_person,
                    "minPersonHeightPx": settings.helmet_min_person_height_px,
                }
            },
        },
    }


async def send_bootstrap_payload(
    entry: ManagedRun,
    proc: asyncio.subprocess.Process,
    settings: Settings,
) -> bool:
    if proc.stdin is None:
        return True
    payload = bootstrap_payload(entry, settings)
    raw = (json.dumps(payload, ensure_ascii=False) + "\n").encode("utf-8")
    try:
        proc.stdin.write(raw)
        await asyncio.wait_for(proc.stdin.drain(), timeout=3.0)
        return True
    except TimeoutError:
        transport = getattr(proc.stdin, "transport", None)
        if transport is not None:
            transport.abort()
        return False
    except (BrokenPipeError, ConnectionResetError, OSError):
        return False


async def drain_run_readers(entry: ManagedRun) -> None:
    """Wait briefly for stdout/stderr reader tasks, cancelling any stalled readers."""
    tasks = [t for t in (entry.stdout_task, entry.stderr_task) if t is not None]
    if not tasks:
        return
    try:
        await asyncio.wait_for(asyncio.gather(*tasks, return_exceptions=True), timeout=2.0)
    except TimeoutError:
        for t in tasks:
            if not t.done():
                t.cancel()
        await asyncio.gather(*tasks, return_exceptions=True)
    finally:
        entry.stdout_task = None
        entry.stderr_task = None


async def cleanup_run_resources(entry: ManagedRun, *, closing: bool) -> None:
    """Clean up leftover stdio readers, child process, and ensure terminal state on exit."""
    if entry.stdout_task is not None or entry.stderr_task is not None:
        for task in (entry.stdout_task, entry.stderr_task):
            if task is not None and not task.done():
                task.cancel()
        await asyncio.gather(
            *(t for t in (entry.stdout_task, entry.stderr_task) if t is not None),
            return_exceptions=True,
        )
        entry.stdout_task = None
        entry.stderr_task = None
    leftover_proc = entry.process
    if leftover_proc is not None and leftover_proc.returncode is None:
        try:
            leftover_proc.kill()
        except OSError:
            pass
        try:
            await asyncio.wait_for(leftover_proc.wait(), timeout=1.0)
        except (TimeoutError, OSError):
            pass
    entry.process = None
    entry.pid = None
    entry.stream_url = None
    if entry.actual_state not in TERMINAL_RUN_STATES:
        final_state = RunState.STOPPED if (entry.stop_requested or closing) else RunState.FAILED
        final_phase = (
            RunPhase.STOPPED if final_state == RunState.STOPPED else RunPhase.SUPERVISOR_ERROR
        )
        entry.transition(final_state, final_phase)
