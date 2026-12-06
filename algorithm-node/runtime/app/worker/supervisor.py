"""Bounded async subprocess supervisor and watchdog for algorithm-runtime workers."""

from __future__ import annotations

import asyncio
import json
import logging
import os
import signal
import subprocess
import sys
from collections import deque
from collections.abc import Callable
from dataclasses import dataclass, field
from datetime import UTC, datetime
from pathlib import Path
from time import monotonic
from typing import Any

from app.config.profile import PROJECT_DIR
from app.config.settings import Settings
from app.diagnostics.logging import redact
from app.worker.protocol import ObservationWindow, RunState, RunStatus, StartRunRequest

LOG = logging.getLogger("streamfusion.worker.supervisor")

ACTIVE_STATES: frozenset[RunState] = frozenset(
    {"PREPARING", "CONNECTING", "RUNNING", "DEGRADED", "RECONNECTING"}
)
NON_TERMINAL_STATES: frozenset[RunState] = ACTIVE_STATES | {"STOPPING"}
# Workers may only report operational states; control/terminal states belong to the supervisor.
VALID_WORKER_STATES: frozenset[str] = frozenset(
    {"PREPARING", "CONNECTING", "RUNNING", "DEGRADED", "RECONNECTING"}
)
MAX_RETAINED_TERMINATED = 128
MAX_FENCED_INSTANCES = 256
MAX_STDERR_LINES = 32
MAX_STDERR_LINE_CHARS = 256
MAX_STDERR_TAIL_CHARS = 1024
MAX_STDOUT_LINE_BYTES = 65536
MAX_STDERR_LINE_BYTES = 65536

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


class SupervisorConflict(Exception):
    def __init__(self, message: str) -> None:
        super().__init__(message)


class SupervisorCapacityError(Exception):
    def __init__(self, message: str) -> None:
        super().__init__(message)


def _utc_now() -> str:
    return datetime.now(UTC).isoformat().replace("+00:00", "Z")


def _signal_name(returncode: int | None) -> str | None:
    if returncode is None or returncode >= 0:
        return None
    signum = -returncode
    try:
        return signal.Signals(signum).name
    except ValueError:
        return f"SIG{signum}"


def _worker_env() -> dict[str, str]:
    # Strict allowlist so host/agent/platform/control secrets never leak into worker subprocesses.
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
class _ManagedRun:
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
    last_result_at: str | None = None
    pid: int | None = None
    restart_count: int = 0
    restart_timestamps: deque[float] = field(default_factory=deque)
    exit_code: int | None = None
    signal_name: str | None = None
    stderr_lines: deque[str] = field(default_factory=lambda: deque(maxlen=MAX_STDERR_LINES))
    reason_code: str | None = None
    message: str | None = None
    stop_requested: bool = False
    stalled: bool = False
    process: asyncio.subprocess.Process | None = None
    runner_task: asyncio.Task[None] | None = None
    stdout_task: asyncio.Task[None] | None = None
    stderr_task: asyncio.Task[None] | None = None
    stop_event: asyncio.Event = field(default_factory=asyncio.Event)
    lease_timer: asyncio.TimerHandle | None = None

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
            lastResultAt=self.last_result_at,
            restartCount=self.restart_count,
            exitCode=self.exit_code,
            signal=self.signal_name,
            stderrTail=self.stderr_tail(),
            reasonCode=self.reason_code,
            message=self.message,
        )


async def _iter_bounded_lines(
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


class WorkerSupervisor:
    def __init__(
        self,
        settings: Settings,
        *,
        command_factory: Callable[[StartRunRequest], list[str]] | None = None,
        backoff_base_seconds: float = 1.0,
    ) -> None:
        self._settings = settings
        self._command_factory = command_factory or default_command_factory
        self._backoff_base = max(0.05, backoff_base_seconds)
        self._runs: dict[str, _ManagedRun] = {}
        self._terminated_order: deque[str] = deque()
        self._seen_instances: set[str] = set()
        self._fenced_instances: deque[str] = deque(maxlen=MAX_FENCED_INSTANCES)
        self._lock = asyncio.Lock()
        self._watchdog_task: asyncio.Task[None] | None = None
        self._closing = False

    def start(self) -> None:
        if self._watchdog_task is None or self._watchdog_task.done():
            self._closing = False
            self._watchdog_task = asyncio.create_task(self._watchdog_loop(), name="worker-watchdog")

    async def shutdown(self) -> None:
        self._closing = True
        if self._watchdog_task is not None:
            self._watchdog_task.cancel()
            try:
                await self._watchdog_task
            except asyncio.CancelledError:
                pass
            self._watchdog_task = None
        async with self._lock:
            run_ids = [
                run_id
                for run_id, entry in self._runs.items()
                if entry.actual_state in NON_TERMINAL_STATES
            ]
        await asyncio.gather(*(self.stop_run(run_id) for run_id in run_ids), return_exceptions=True)

    def active_run_count(self) -> int:
        return sum(1 for entry in self._runs.values() if entry.actual_state in ACTIVE_STATES)

    def available_slots(self) -> int:
        return max(0, self._settings.max_workers - self._non_terminal_run_count())

    def _non_terminal_run_count(self) -> int:
        return sum(1 for entry in self._runs.values() if entry.actual_state in NON_TERMINAL_STATES)

    def list_runs(self) -> list[RunStatus]:
        return [entry.to_status() for entry in self._runs.values()]

    def get_run(self, run_id: str) -> RunStatus | None:
        entry = self._runs.get(run_id)
        return entry.to_status() if entry is not None else None

    async def start_run(self, request: StartRunRequest) -> tuple[RunStatus, bool]:
        run_id = str(request.runId)
        async with self._lock:
            if self._closing:
                raise SupervisorCapacityError("runtime supervisor is shutting down")
            if request.agentInstanceId in self._fenced_instances:
                raise SupervisorConflict("agent instance has been fenced")
            existing = self._runs.get(run_id)
            if existing is not None:
                if (
                    existing.request.assignmentId == request.assignmentId
                    and existing.request.taskId == request.taskId
                    and existing.request.taskVersion == request.taskVersion
                    and existing.request.assignmentEpoch == request.assignmentEpoch
                    and existing.request.agentInstanceId == request.agentInstanceId
                    and existing.request.sha256 == request.sha256
                ):
                    return existing.to_status(), False
                raise SupervisorConflict("runId already exists with different assignment metadata")

            for other in self._runs.values():
                if (
                    other.actual_state in NON_TERMINAL_STATES
                    and other.request.agentInstanceId == request.agentInstanceId
                    and other.request.assignmentId == request.assignmentId
                    and other.request.taskVersion == request.taskVersion
                ):
                    raise SupervisorConflict(
                        "a non-terminal run already exists for this assignment version"
                    )

            if self.available_slots() == 0:
                raise SupervisorCapacityError("runtime max_workers capacity reached")

            self._seen_instances.add(request.agentInstanceId)
            stream_url = request.streamUrl.get_secret_value() if request.streamUrl else None
            stored_request = request.model_copy(update={"streamUrl": None})
            now_str = _utc_now()
            entry = _ManagedRun(
                request=stored_request,
                run_id=run_id,
                stream_url=stream_url,
                windows=list(request.windows),
                actual_state="PREPARING",
                phase="STARTING",
                started_at=now_str,
                updated_at=now_str,
            )
            if request.leaseExpiresAt is not None:
                self._schedule_expiry(entry, request.leaseExpiresAt)
            self._runs[run_id] = entry
            entry.runner_task = asyncio.create_task(
                self._supervise_run(entry), name=f"worker-{run_id[:8]}"
            )
            return entry.to_status(), True

    def renew_lease(self, run_id: str, deadline: datetime) -> RunStatus | None:
        entry = self._runs.get(run_id)
        if entry is None:
            return None
        if entry.actual_state not in ACTIVE_STATES:
            raise SupervisorConflict("run is no longer active")
        self._schedule_expiry(entry, deadline)
        return entry.to_status()

    def _schedule_expiry(self, entry: _ManagedRun, deadline: datetime) -> None:
        loop = asyncio.get_running_loop()
        remaining = (deadline - datetime.now(UTC)).total_seconds()
        if remaining <= 0 or (entry.lease_timer and entry.lease_timer.when() <= loop.time()):
            raise SupervisorConflict("run lease expired")
        if entry.lease_timer:
            entry.lease_timer.cancel()
        entry.lease_timer = loop.call_later(remaining, self._expire_lease, entry)

    def _expire_lease(self, entry: _ManagedRun) -> None:
        if entry.actual_state not in ACTIVE_STATES:
            return
        entry.stop_requested = True
        entry.stop_event.set()
        entry.actual_state = "STOPPING"
        entry.reason_code = "LEASE_EXPIRED"
        entry.updated_at = _utc_now()
        LOG.warning("Worker lease expired taskId=%s runId=%s", entry.request.taskId, entry.run_id)
        if entry.process is not None and entry.process.returncode is None:
            try:
                entry.process.kill()
            except ProcessLookupError:
                pass

    async def update_windows(
        self, run_id: str, windows: list[ObservationWindow]
    ) -> RunStatus | None:
        async with self._lock:
            entry = self._runs.get(run_id)
            if entry is None:
                return None
            entry.windows = list(windows)
            entry.updated_at = _utc_now()
            proc = entry.process
            status_snapshot = entry.to_status()

        if proc is not None and proc.returncode is None and proc.stdin is not None:
            line = (
                json.dumps(
                    {"type": "windows", "windows": [w.model_dump() for w in windows]},
                    ensure_ascii=False,
                )
                + "\n"
            ).encode("utf-8")
            try:
                proc.stdin.write(line)
                await asyncio.wait_for(proc.stdin.drain(), timeout=2.0)
            except (BrokenPipeError, ConnectionResetError, OSError, TimeoutError):
                pass
        return status_snapshot

    async def stop_run(self, run_id: str) -> RunStatus | None:
        async with self._lock:
            entry = self._runs.get(run_id)
            if entry is None:
                return None
            if entry.actual_state in {"STOPPED", "FAILED"}:
                return entry.to_status()
            entry.stop_requested = True
            entry.stop_event.set()
            entry.actual_state = "STOPPING"
            entry.phase = "STOPPING"
            entry.updated_at = _utc_now()
            proc = entry.process
            task = entry.runner_task

        if proc is not None and proc.returncode is None:
            await self._terminate_process(proc)
        if task is not None:
            try:
                await asyncio.wait_for(
                    asyncio.shield(task), timeout=self._settings.stop_grace_seconds + 2.0
                )
            except TimeoutError:
                task.cancel()
                try:
                    await task
                except asyncio.CancelledError:
                    pass
            except asyncio.CancelledError:
                # Another concurrent caller may have timed out and cancelled runner_task.
                pass
        return entry.to_status()

    async def fence(self, agent_instance_id: str) -> int:
        async with self._lock:
            for inst in self._seen_instances:
                if inst != agent_instance_id and inst not in self._fenced_instances:
                    self._fenced_instances.append(inst)
            self._seen_instances = {agent_instance_id}
            if agent_instance_id in self._fenced_instances:
                self._fenced_instances = deque(
                    (i for i in self._fenced_instances if i != agent_instance_id),
                    maxlen=MAX_FENCED_INSTANCES,
                )
            stale_ids = [
                run_id
                for run_id, entry in self._runs.items()
                if entry.request.agentInstanceId != agent_instance_id
                and entry.actual_state in NON_TERMINAL_STATES
            ]
        if not stale_ids:
            return 0
        LOG.info(
            "Fencing stale runtime runs currentInstance=%s count=%d",
            agent_instance_id,
            len(stale_ids),
        )
        results = await asyncio.gather(
            *(self.stop_run(run_id) for run_id in stale_ids), return_exceptions=True
        )
        return sum(
            1 for item in results if not isinstance(item, BaseException) and item is not None
        )

    async def _terminate_process(self, proc: asyncio.subprocess.Process) -> None:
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
            await asyncio.wait_for(proc.wait(), timeout=self._settings.stop_grace_seconds)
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

    def _record_terminated(self, run_id: str) -> None:
        entry = self._runs.get(run_id)
        if entry and entry.lease_timer:
            entry.lease_timer.cancel()
            entry.lease_timer = None
        if run_id in self._terminated_order:
            return
        self._terminated_order.append(run_id)
        while len(self._terminated_order) > MAX_RETAINED_TERMINATED:
            oldest = self._terminated_order.popleft()
            existing = self._runs.get(oldest)
            if existing is not None and existing.actual_state in {"STOPPED", "FAILED"}:
                self._runs.pop(oldest, None)

    async def _drain_readers(self, entry: _ManagedRun) -> None:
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

    async def _supervise_run(self, entry: _ManagedRun) -> None:
        try:
            while not entry.stop_requested and not self._closing:
                entry.stalled = False
                entry.exit_code = None
                entry.signal_name = None
                entry.last_healthy_mono = monotonic()
                entry.updated_at = _utc_now()
                cmd = self._command_factory(entry.request)
                try:
                    proc = await asyncio.create_subprocess_exec(
                        *cmd,
                        stdin=asyncio.subprocess.PIPE,
                        stdout=asyncio.subprocess.PIPE,
                        stderr=asyncio.subprocess.PIPE,
                        env=_worker_env(),
                        creationflags=getattr(subprocess, "CREATE_NO_WINDOW", 0),
                    )
                except OSError as exc:
                    entry.actual_state = "FAILED"
                    entry.phase = "SPAWN_FAILED"
                    entry.reason_code = "WORKER_CRASHED"
                    entry.message = redact(str(exc))[:256]
                    entry.updated_at = _utc_now()
                    LOG.error(
                        "Worker spawn failed taskId=%s runId=%s error=%s",
                        entry.request.taskId,
                        entry.run_id,
                        entry.message,
                    )
                    self._record_terminated(entry.run_id)
                    return

                async with self._lock:
                    if entry.stop_requested or self._closing:
                        entry.process = proc
                        entry.pid = proc.pid
                        should_abort = True
                    else:
                        entry.process = proc
                        entry.pid = proc.pid
                        entry.actual_state = "CONNECTING"
                        entry.phase = "SPAWNED"
                        entry.updated_at = _utc_now()
                        should_abort = False

                if should_abort:
                    await self._terminate_process(proc)
                    await self._drain_readers(entry)
                    entry.process = None
                    entry.pid = None
                    entry.actual_state = "STOPPED"
                    entry.phase = "STOPPED"
                    entry.updated_at = _utc_now()
                    self._record_terminated(entry.run_id)
                    return

                LOG.info(
                    "Worker started taskId=%s runId=%s assignmentId=%s pid=%s",
                    entry.request.taskId,
                    entry.run_id,
                    entry.request.assignmentId,
                    proc.pid,
                )

                # Start pipe readers BEFORE writing bootstrap to eliminate pipe buffer deadlocks.
                entry.stdout_task = asyncio.create_task(self._read_stdout(entry, proc.stdout))
                entry.stderr_task = asyncio.create_task(self._read_stderr(entry, proc.stderr))

                bootstrap_ok = await self._send_bootstrap(entry, proc)
                if not bootstrap_ok:
                    await self._terminate_process(proc)

                returncode = await proc.wait()
                await self._drain_readers(entry)

                entry.process = None
                entry.pid = None
                entry.exit_code = returncode
                entry.signal_name = _signal_name(returncode)
                entry.updated_at = _utc_now()

                if entry.stop_requested or self._closing:
                    entry.actual_state = "STOPPED"
                    entry.phase = "STOPPED"
                    entry.message = None
                    LOG.info(
                        "Worker stopped cleanly taskId=%s runId=%s exitCode=%s signal=%s",
                        entry.request.taskId,
                        entry.run_id,
                        entry.exit_code,
                        entry.signal_name or "-",
                    )
                    self._record_terminated(entry.run_id)
                    return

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
                    entry.actual_state = "FAILED"
                    entry.phase = "BOOTSTRAP_TIMEOUT"
                    entry.reason_code = "WORKER_CRASHED"
                    entry.message = stderr_summary or "worker failed to read bootstrap payload"
                    self._record_terminated(entry.run_id)
                    return

                # Exit code 2 denotes non-retryable specification error.
                if returncode == 2:
                    entry.actual_state = "FAILED"
                    entry.phase = "INVALID_SPEC"
                    entry.reason_code = "INVALID_SPEC"
                    entry.message = stderr_summary or "worker rejected task spec"
                    self._record_terminated(entry.run_id)
                    return

                now_mono = monotonic()
                window = float(self._settings.restart_window_seconds)
                while entry.restart_timestamps and now_mono - entry.restart_timestamps[0] > window:
                    entry.restart_timestamps.popleft()

                if len(entry.restart_timestamps) >= self._settings.max_restarts:
                    entry.actual_state = "FAILED"
                    entry.phase = "CIRCUIT_OPEN"
                    entry.reason_code = "WORKER_STALLED" if entry.stalled else "WORKER_CRASHED"
                    entry.message = (
                        stderr_summary
                        or f"worker exceeded max restarts ({self._settings.max_restarts})"
                    )
                    LOG.error(
                        "Worker circuit breaker opened taskId=%s runId=%s "
                        "reasonCode=%s restarts=%d",
                        entry.request.taskId,
                        entry.run_id,
                        entry.reason_code,
                        entry.restart_count,
                    )
                    self._record_terminated(entry.run_id)
                    return

                entry.restart_timestamps.append(now_mono)
                entry.restart_count += 1
                entry.actual_state = "RECONNECTING"
                entry.phase = "BACKOFF"
                entry.updated_at = _utc_now()
                backoff = min(10.0, self._backoff_base * (2 ** (len(entry.restart_timestamps) - 1)))
                try:
                    await asyncio.wait_for(entry.stop_event.wait(), timeout=backoff)
                except TimeoutError:
                    continue
        except asyncio.CancelledError:
            raise
        except Exception as exc:
            entry.actual_state = "FAILED"
            entry.phase = "SUPERVISOR_ERROR"
            entry.reason_code = "WORKER_CRASHED"
            entry.message = redact(str(exc))[:256]
            entry.updated_at = _utc_now()
            LOG.exception(
                "Unexpected supervisor error taskId=%s runId=%s", entry.request.taskId, entry.run_id
            )
        finally:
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
            if entry.actual_state not in {"STOPPED", "FAILED"}:
                entry.actual_state = (
                    "STOPPED" if (entry.stop_requested or self._closing) else "FAILED"
                )
                entry.phase = "STOPPED" if entry.actual_state == "STOPPED" else "SUPERVISOR_ERROR"
                entry.updated_at = _utc_now()
            self._record_terminated(entry.run_id)

    async def _send_bootstrap(self, entry: _ManagedRun, proc: asyncio.subprocess.Process) -> bool:
        if proc.stdin is None:
            return True
        payload = {
            "runId": entry.run_id,
            "taskId": entry.request.taskId,
            "assignmentId": entry.request.assignmentId,
            "taskVersion": entry.request.taskVersion,
            "assignmentEpoch": entry.request.assignmentEpoch,
            "spec": entry.request.spec,
            "streamUrl": entry.stream_url,
            "windows": [w.model_dump() for w in entry.windows],
            "heartbeatSeconds": self._settings.worker_heartbeat_seconds,
        }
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

    async def _read_stdout(self, entry: _ManagedRun, stream: asyncio.StreamReader | None) -> None:
        if stream is None:
            return
        async for line in _iter_bounded_lines(stream, max_line_bytes=MAX_STDOUT_LINE_BYTES):
            text = line.strip()
            if not text:
                continue
            try:
                msg = json.loads(text)
            except ValueError:
                continue
            if not isinstance(msg, dict):
                continue
            self._apply_worker_event(entry, msg)

    def _apply_worker_event(self, entry: _ManagedRun, msg: dict[str, Any]) -> None:
        if entry.stop_requested or self._closing or entry.stalled:
            return
        state_raw = msg.get("state")
        if isinstance(state_raw, str) and state_raw in VALID_WORKER_STATES:
            entry.actual_state = state_raw  # type: ignore[assignment]
        phase_raw = msg.get("phase")
        if isinstance(phase_raw, str) and phase_raw:
            entry.phase = phase_raw[:64]
        now_str = _utc_now()
        entry.updated_at = now_str
        entry.last_healthy_mono = monotonic()
        if isinstance(msg.get("lastHealthyAt"), str):
            entry.last_healthy_at = str(msg["lastHealthyAt"])[:64]
        elif entry.actual_state == "RUNNING":
            entry.last_healthy_at = now_str
        if isinstance(msg.get("lastFrameAt"), str):
            entry.last_frame_at = str(msg["lastFrameAt"])[:64]
        if isinstance(msg.get("lastInferenceAt"), str):
            entry.last_inference_at = str(msg["lastInferenceAt"])[:64]
        if isinstance(msg.get("lastResultAt"), str):
            entry.last_result_at = str(msg["lastResultAt"])[:64]

    async def _read_stderr(self, entry: _ManagedRun, stream: asyncio.StreamReader | None) -> None:
        if stream is None:
            return
        async for raw_line in _iter_bounded_lines(stream, max_line_bytes=MAX_STDERR_LINE_BYTES):
            line = redact(raw_line.strip())[:MAX_STDERR_LINE_CHARS]
            if line:
                entry.stderr_lines.append(line)

    async def _watchdog_loop(self) -> None:
        interval = max(0.1, min(1.0, self._settings.stall_timeout_seconds / 4.0))
        while not self._closing:
            try:
                await asyncio.sleep(interval)
                now_mono = monotonic()
                timeout = self._settings.stall_timeout_seconds
                stalled_procs: list[tuple[_ManagedRun, asyncio.subprocess.Process]] = []
                for entry in list(self._runs.values()):
                    if (
                        entry.stop_requested
                        or entry.process is None
                        or entry.process.returncode is not None
                        or entry.actual_state not in ACTIVE_STATES
                    ):
                        continue
                    if now_mono - entry.last_healthy_mono > timeout:
                        entry.stalled = True
                        entry.phase = "STALLED"
                        entry.updated_at = _utc_now()
                        stalled_procs.append((entry, entry.process))
                if stalled_procs:
                    for entry, proc in stalled_procs:
                        LOG.warning(
                            "Worker stalled past timeout taskId=%s runId=%s "
                            "pid=%s lastHealthyAt=%s",
                            entry.request.taskId,
                            entry.run_id,
                            proc.pid,
                            entry.last_healthy_at or "-",
                        )
                    await asyncio.gather(
                        *(self._terminate_process(proc) for _, proc in stalled_procs),
                        return_exceptions=True,
                    )
            except asyncio.CancelledError:
                raise
            except Exception:
                LOG.exception("Watchdog loop error")
