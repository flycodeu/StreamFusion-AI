"""Bounded async subprocess supervisor and watchdog for algorithm-runtime workers."""

from __future__ import annotations

import asyncio
import logging
import subprocess
from collections import deque
from collections.abc import Callable
from datetime import UTC, datetime
from time import monotonic
from typing import Any, Literal
from uuid import uuid4

from app.config.settings import Settings
from app.core.enums import (
    ACTIVE_RUN_STATES,
    NON_TERMINAL_RUN_STATES,
    TERMINAL_RUN_STATES,
    FenceScope,
    ReasonCode,
    RunPhase,
    RunState,
    RuntimeErrorCode,
)
from app.core.errors import CapacityError, ConflictError
from app.core.time_utils import utc_now_iso
from app.diagnostics.logging import redact
from app.worker.admission import ModelAdmission
from app.worker.event_codec import (
    apply_worker_event,
    classify_worker_exit,
    collect_stalled_runs,
    read_stderr_loop,
    read_stdout_loop,
)
from app.worker.event_queue import PendingEventQueue
from app.worker.lease_manager import (
    acquire_preview_for_entry,
    cancel_run_timers,
    expire_lease_entry,
    expire_preview_viewer_for_entry,
    release_preview_for_entry,
    schedule_lease_expiry,
)
from app.worker.process_io import (
    ManagedRun,
    cleanup_run_resources,
    default_command_factory,
    drain_run_readers,
    send_bootstrap_payload,
    send_stdin_command,
    signal_name,
    terminate_process,
    worker_env,
)
from app.worker.protocol import (
    ObservationWindow,
    PreviewLeaseResponse,
    RunStatus,
    StartRunRequest,
)
from app.worker.shared_process import SharedWorker, scoped_command

LOG = logging.getLogger("streamfusion.worker.supervisor")

ACTIVE_STATES = ACTIVE_RUN_STATES
NON_TERMINAL_STATES = NON_TERMINAL_RUN_STATES
MAX_RETAINED_TERMINATED = 128
MAX_FENCED_INSTANCES = 256
_ManagedRun = ManagedRun
_signal_name = signal_name
_worker_env = worker_env


class SupervisorConflict(ConflictError):
    def __init__(
        self,
        message: str,
        *,
        code: RuntimeErrorCode = RuntimeErrorCode.CONFLICT,
    ) -> None:
        super().__init__(message, code=code)


class SupervisorCapacityError(CapacityError):
    pass


def _utc_now() -> str:
    return utc_now_iso()


class WorkerSupervisor:
    def __init__(
        self,
        settings: Settings,
        *,
        command_factory: Callable[[StartRunRequest], list[str]] | None = None,
        backoff_base_seconds: float = 1.0,
    ) -> None:
        self._settings = settings
        self.admission = ModelAdmission(settings)
        self._shared = (
            SharedWorker(settings, self._apply_worker_event) if command_factory is None else None
        )
        self._command_factory = command_factory or default_command_factory
        self._backoff_base = max(0.05, backoff_base_seconds)
        self._runs: dict[str, _ManagedRun] = {}
        self._terminated_order: deque[str] = deque()
        self._event_queue = PendingEventQueue(settings.effective_staging_dir())
        self._seen_instances: set[str] = set()
        self._fenced_instances: deque[str] = deque(maxlen=MAX_FENCED_INSTANCES)
        self._lock = asyncio.Lock()
        self._watchdog_task: asyncio.Task[None] | None = None
        self._closing = False

    def start(self) -> None:
        if self._watchdog_task is None or self._watchdog_task.done():
            self._closing = False
            self._event_queue.load_initial()
            self._watchdog_task = asyncio.create_task(self._watchdog_loop(), name="worker-watchdog")

    def _enqueue_event(self, delivery: dict[str, Any]) -> None:
        self._event_queue.enqueue(delivery)

    def list_pending_events(
        self, *, limit: int | None = None, include_intents: bool = False
    ) -> list[dict[str, Any]]:
        return self._event_queue.list_pending(limit=limit, include_intents=include_intents)

    def ack_event(self, event_id: str) -> bool:
        return self._event_queue.ack(event_id)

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
        if self._shared:
            await self._shared.shutdown()
            draining = [
                entry.runner_task
                for entry in self._runs.values()
                if entry.runner_task is not None and not entry.runner_task.done()
            ]
            if draining:
                _, pending = await asyncio.wait(draining, timeout=3)
                if pending:
                    LOG.warning("Timed out draining %s worker runs on shutdown", len(pending))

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
        # A fence arriving during model resolution must cover this in-progress start too.
        self._seen_instances.add(request.agentInstanceId)
        resolved = await self.admission.resolve(request) if run_id not in self._runs else {}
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

            stream_url = request.streamUrl.get_secret_value() if request.streamUrl else None
            stored_request = request.model_copy(update={"streamUrl": None})
            now_str = _utc_now()
            entry = _ManagedRun(
                request=stored_request,
                run_id=run_id,
                stream_url=stream_url,
                windows=list(request.windows),
                actual_state=RunState.PREPARING,
                phase=RunPhase.STARTING.value,
                started_at=now_str,
                updated_at=now_str,
                preview_push_base_url=(
                    request.previewTarget.pushBaseUrl.strip() if request.previewTarget else None
                ),
                preview_ffmpeg_bin=(
                    request.previewTarget.ffmpegBin.strip()
                    if request.previewTarget and request.previewTarget.ffmpegBin
                    else None
                ),
            )
            entry.pinned_models = self.admission.reserve(request, resolved)
            entry.pinned_model_signatures = {code: plan[1] for code, plan in resolved.items()}
            try:
                if request.leaseExpiresAt is not None:
                    self._schedule_expiry(entry, request.leaseExpiresAt)
                self._runs[run_id] = entry
                entry.runner_task = asyncio.create_task(
                    self._supervise_run(entry), name=f"worker-{run_id[:8]}"
                )
            except Exception:
                cancel_run_timers(entry)
                self._runs.pop(run_id, None)
                self.admission.release(run_id)
                raise
            return entry.to_status(), True

    async def renew_lease(self, run_id: str, deadline: datetime) -> RunStatus | None:
        entry = self._runs.get(run_id)
        if entry is None:
            return None
        if entry.stop_requested or entry.actual_state not in ACTIVE_STATES:
            raise SupervisorConflict("run is no longer active")
        if deadline <= datetime.now(UTC):
            raise SupervisorConflict("run lease expired")
        if entry.generation:
            await self._confirmed_control(
                entry, {"type": "lease", "leaseExpiresAt": deadline.isoformat()}
            )
        self._schedule_expiry(entry, deadline)
        return entry.to_status()

    def _schedule_expiry(self, entry: _ManagedRun, deadline: datetime) -> None:
        schedule_lease_expiry(
            entry, deadline, on_expire=self._expire_lease, conflict_cls=SupervisorConflict
        )

    def _expire_lease(self, entry: _ManagedRun) -> None:
        expire_lease_entry(entry)

    async def _confirmed_control(self, entry: _ManagedRun, payload: dict[str, Any]) -> None:
        # Registration and writes are serialized on this event loop. Never wait for
        # acknowledgements under the node lock, even for a stalled control channel.
        proc = entry.process
        if entry.stop_requested or proc is None or proc.returncode is not None:
            raise SupervisorConflict("worker is unavailable")
        kind = str(payload["type"])
        expected = f"{kind}_applied"
        if expected in entry.pending_controls:
            raise SupervisorConflict(f"another {kind} update is awaiting confirmation")
        request_id = uuid4().hex
        ack = asyncio.get_running_loop().create_future()
        entry.pending_controls[expected] = (request_id, ack)
        try:
            command = scoped_command(entry, {**payload, "requestId": request_id})
            if not await self._send_stdin_command(proc, command):
                raise SupervisorConflict(f"worker did not receive the {kind} update")
            applied = await asyncio.wait_for(ack, timeout=2)
            if not applied or entry.process is not proc or entry.stop_requested:
                raise SupervisorConflict(f"worker changed while applying the {kind} update")
        except TimeoutError:
            raise SupervisorConflict(f"worker did not confirm the {kind} update") from None
        finally:
            entry.pending_controls.pop(expected, None)

    async def _send_stdin_command(
        self, proc: asyncio.subprocess.Process | None, payload: dict[str, Any]
    ) -> bool:
        return await send_stdin_command(proc, payload)

    async def acquire_preview_lease(
        self,
        run_id: str,
        viewer_id: str | None = None,
        ttl_seconds: float = 30.0,
        *,
        push_base_url: str | None = None,
        ffmpeg_bin: str | None = None,
    ) -> PreviewLeaseResponse | None:
        async with self._lock:
            entry = self._runs.get(run_id)
            if entry is None:
                return None
            lease, should_send_cmd, cmd_payload, proc = acquire_preview_for_entry(
                entry,
                viewer_id=viewer_id,
                ttl_seconds=ttl_seconds,
                push_base_url=push_base_url,
                ffmpeg_bin=ffmpeg_bin,
                on_expire=self._expire_preview_viewer,
                conflict_cls=SupervisorConflict,
            )
        if should_send_cmd and proc is not None:
            if entry.generation:
                try:
                    await self._confirmed_control(entry, cmd_payload)
                except SupervisorConflict:
                    await self.release_preview_lease(run_id, lease.viewerId)
                    raise
            else:
                await self._send_stdin_command(proc, cmd_payload)
        return lease

    async def release_preview_lease(self, run_id: str, viewer_id: str) -> int | None:
        async with self._lock:
            entry = self._runs.get(run_id)
            if entry is None:
                return None
            remaining, should_disable, proc = release_preview_for_entry(entry, viewer_id=viewer_id)
        if should_disable and proc is not None:
            await self._disable_preview_if_idle(entry, proc)
        return remaining

    async def _disable_preview_if_idle(
        self, entry: _ManagedRun, proc: asyncio.subprocess.Process
    ) -> None:
        # An expiration callback can be delayed until after a new viewer has joined.
        if entry.process is proc and not entry.preview_viewers:
            await self._send_stdin_command(
                proc, scoped_command(entry, {"type": "preview", "enabled": False})
            )

    def _expire_preview_viewer(self, run_id: str, viewer_id: str) -> None:
        entry = self._runs.get(run_id)
        if entry is None:
            return
        proc = expire_preview_viewer_for_entry(entry, viewer_id=viewer_id)
        if proc is not None:
            asyncio.create_task(self._disable_preview_if_idle(entry, proc))

    async def update_windows(
        self, run_id: str, windows: list[ObservationWindow]
    ) -> RunStatus | None:
        entry = self._runs.get(run_id)
        if entry is None:
            return None
        await self._confirmed_control(
            entry,
            {
                "type": "windows",
                "windows": [window.model_dump() for window in windows],
            },
        )
        entry.windows = list(windows)
        entry.updated_at = _utc_now()
        return entry.to_status()

    async def stop_run(self, run_id: str, *, handover: bool = False) -> RunStatus | None:
        async with self._lock:
            entry = self._runs.get(run_id)
            if entry is None:
                return None
            if entry.actual_state in TERMINAL_RUN_STATES:
                return entry.to_status()
            if not entry.stop_requested:
                entry.handover = handover
                entry.stop_requested = True
                entry.stop_event.set()
                entry.transition(RunState.STOPPING, RunPhase.STOPPING)
            elif not handover:
                # A manual stop wins over a concurrent Agent handover or fence.
                entry.handover = False
            proc = entry.process
            task = entry.runner_task

        if self._shared is None and proc is not None and proc.returncode is None:
            await self._terminate_process(proc)
        if task is not None:
            try:
                await asyncio.wait_for(
                    asyncio.shield(task),
                    timeout=12.0 if self._shared else self._settings.stop_grace_seconds + 2.0,
                )
            except TimeoutError:
                if self._shared is not None:
                    # A successful DELETE lets Agent acknowledge STOPPED. Keep the seat
                    # reserved and let Agent retry while a bounded source call drains.
                    raise SupervisorConflict("worker is still stopping") from None
                task.cancel()
                try:
                    await task
                except asyncio.CancelledError:
                    pass
            except asyncio.CancelledError:
                pass
        return entry.to_status()

    async def fence(
        self, agent_instance_id: str, scope: Literal["ALL", "PLATFORM", "LOCAL"] = "ALL"
    ) -> int:
        def _in_scope(identifier: str) -> bool:
            if scope == FenceScope.ALL:
                return True
            if scope == FenceScope.LOCAL:
                return identifier.startswith("local-")
            return not identifier.startswith("local-")

        async with self._lock:
            for inst in self._seen_instances:
                if (
                    _in_scope(inst)
                    and inst != agent_instance_id
                    and inst not in self._fenced_instances
                ):
                    self._fenced_instances.append(inst)
            self._seen_instances = {
                inst for inst in self._seen_instances if not _in_scope(inst)
            } | {agent_instance_id}
            if agent_instance_id in self._fenced_instances:
                self._fenced_instances = deque(
                    (i for i in self._fenced_instances if i != agent_instance_id),
                    maxlen=MAX_FENCED_INSTANCES,
                )
            stale_ids = [
                run_id
                for run_id, entry in self._runs.items()
                if _in_scope(entry.request.assignmentId)
                and entry.request.agentInstanceId != agent_instance_id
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
            *(self.stop_run(run_id, handover=True) for run_id in stale_ids),
            return_exceptions=True,
        )
        if any(isinstance(item, BaseException) for item in results):
            raise SupervisorConflict("one or more fenced runs are still stopping")
        return sum(item is not None for item in results)

    async def _terminate_process(self, proc: asyncio.subprocess.Process) -> None:
        await terminate_process(proc, grace_seconds=self._settings.stop_grace_seconds)

    def _record_terminated(self, run_id: str) -> None:
        entry = self._runs.get(run_id)
        self.admission.release(run_id, handover=bool(entry and entry.handover))
        if entry:
            cancel_run_timers(entry)
        if run_id in self._terminated_order:
            return
        self._terminated_order.append(run_id)
        while len(self._terminated_order) > MAX_RETAINED_TERMINATED:
            oldest = self._terminated_order.popleft()
            existing = self._runs.get(oldest)
            if existing is not None and existing.actual_state in TERMINAL_RUN_STATES:
                self._runs.pop(oldest, None)

    async def _drain_readers(self, entry: _ManagedRun) -> None:
        await drain_run_readers(entry)

    def _classify_terminal_exit(
        self,
        entry: _ManagedRun,
        *,
        returncode: int,
        bootstrap_ok: bool,
        process_attempt: int | None = None,
    ) -> float | None:
        return classify_worker_exit(
            entry,
            returncode=returncode,
            bootstrap_ok=bootstrap_ok,
            closing=self._closing,
            restart_window_seconds=float(self._settings.restart_window_seconds),
            max_restarts=self._settings.max_restarts,
            backoff_base=self._backoff_base,
            now_mono=monotonic(),
            process_attempt=process_attempt,
        )

    async def _execute_dedicated(self, entry: _ManagedRun) -> tuple[int, bool, int | None]:
        """Legacy command-factory workers implement the original one-shot pipe contract."""
        proc = await asyncio.create_subprocess_exec(
            *self._command_factory(entry.request),
            stdin=asyncio.subprocess.PIPE,
            stdout=asyncio.subprocess.PIPE,
            stderr=asyncio.subprocess.PIPE,
            env=_worker_env(),
            creationflags=getattr(subprocess, "CREATE_NO_WINDOW", 0),
        )
        entry.process = proc
        entry.pid = proc.pid
        if not entry.stop_requested:
            entry.transition(RunState.CONNECTING, RunPhase.SPAWNED)
        entry.stdout_task = asyncio.create_task(self._read_stdout(entry, proc.stdout))
        entry.stderr_task = asyncio.create_task(self._read_stderr(entry, proc.stderr))
        bootstrap_ok = not entry.stop_requested and await self._send_bootstrap(entry, proc)
        if not bootstrap_ok:
            await self._terminate_process(proc)
        code = await proc.wait()
        await self._drain_readers(entry)
        entry.process = None
        entry.pid = None
        return code, bootstrap_ok, None

    async def _supervise_run(self, entry: _ManagedRun) -> None:
        try:
            while not entry.stop_requested and not self._closing:
                entry.stalled = False
                entry.stop_event.clear()
                entry.exit_code = None
                entry.signal_name = None
                entry.last_healthy_mono = monotonic()
                entry.updated_at = _utc_now()
                try:
                    execute = self._shared.execute if self._shared else self._execute_dedicated
                    code, bootstrap_ok, process_attempt = await execute(entry)
                except OSError as exc:
                    entry.transition(
                        RunState.FAILED,
                        RunPhase.SPAWN_FAILED,
                        reason_code=ReasonCode.WORKER_CRASHED,
                        message=redact(str(exc)),
                    )
                    LOG.error(
                        "Worker spawn failed taskId=%s runId=%s error=%s",
                        entry.request.taskId,
                        entry.run_id,
                        entry.message,
                    )
                    return

                if process_attempt is not None:
                    self.admission.update(entry.run_id, {"models": []})
                await asyncio.to_thread(self._event_queue.recover_finished_run, entry.run_id)
                entry.exit_code = code
                entry.signal_name = _signal_name(code)
                entry.updated_at = _utc_now()
                backoff = self._classify_terminal_exit(
                    entry,
                    returncode=code,
                    bootstrap_ok=bootstrap_ok,
                    process_attempt=process_attempt,
                )
                if backoff is None or entry.stop_requested:
                    return
                entry.stop_event.clear()
                try:
                    await asyncio.wait_for(entry.stop_event.wait(), timeout=backoff)
                except TimeoutError:
                    continue
        except asyncio.CancelledError:
            raise
        except Exception as exc:
            entry.transition(
                RunState.FAILED,
                RunPhase.SUPERVISOR_ERROR,
                reason_code=ReasonCode.WORKER_CRASHED,
                message=redact(str(exc)),
            )
            LOG.exception(
                "Unexpected supervisor error taskId=%s runId=%s", entry.request.taskId, entry.run_id
            )
        finally:
            await self._cleanup_supervise_finally(entry)

    async def _cleanup_supervise_finally(self, entry: _ManagedRun) -> None:
        await cleanup_run_resources(entry, closing=self._closing)
        self._record_terminated(entry.run_id)

    async def _send_bootstrap(self, entry: _ManagedRun, proc: asyncio.subprocess.Process) -> bool:
        return await send_bootstrap_payload(entry, proc, self._settings)

    async def _read_stdout(self, entry: _ManagedRun, stream: asyncio.StreamReader | None) -> None:
        await read_stdout_loop(entry, stream, on_message=self._apply_worker_event)

    def _apply_worker_event(self, entry: _ManagedRun, msg: dict[str, Any]) -> None:
        if entry.stop_requested or entry.stalled or self._closing:
            return
        if entry.lease_timer and entry.lease_timer.when() <= asyncio.get_running_loop().time():
            self._expire_lease(entry)
            return
        kind = msg.get("type")
        if kind == "metrics":
            self.admission.update(entry.run_id, msg)
            return
        if kind == "event":
            delivery = msg.get("delivery")
            if not isinstance(delivery, dict) or delivery.get("runId") != entry.run_id:
                return
        if isinstance(kind, str) and kind.endswith("_applied"):
            pending = entry.pending_controls.get(kind)
            if pending and msg.get("requestId") == pending[0] and not pending[1].done():
                pending[1].set_result(True)
            return
        apply_worker_event(
            entry,
            msg,
            on_event_delivery=self._enqueue_event,
            closing=self._closing,
        )

    async def _read_stderr(self, entry: _ManagedRun, stream: asyncio.StreamReader | None) -> None:
        await read_stderr_loop(entry, stream)

    async def _watchdog_loop(self) -> None:
        interval = max(0.1, min(1.0, self._settings.stall_timeout_seconds / 4.0))
        while not self._closing:
            try:
                await asyncio.sleep(interval)
                stalled_procs = collect_stalled_runs(
                    list(self._runs.values()),
                    timeout_seconds=self._settings.stall_timeout_seconds,
                    now_mono=monotonic(),
                )
                if self._shared and stalled_procs:
                    for entry, _ in stalled_procs:
                        entry.stop_event.set()
                elif stalled_procs:
                    await asyncio.gather(
                        *(self._terminate_process(proc) for _, proc in stalled_procs),
                        return_exceptions=True,
                    )
            except asyncio.CancelledError:
                raise
            except Exception:
                LOG.exception("Watchdog loop error")
