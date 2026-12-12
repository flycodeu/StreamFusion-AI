"""One media subprocess per Runtime, with independent, generation-scoped run channels."""

from __future__ import annotations

import asyncio
import json
import logging
import subprocess
from collections import deque
from collections.abc import Callable
from dataclasses import dataclass, field
from time import monotonic
from typing import Any
from uuid import uuid4

from app.config.settings import Settings
from app.core.enums import PreviewMode, RunPhase, RunState
from app.diagnostics.logging import redact
from app.worker.preview_leases import parse_preview_config
from app.worker.process_io import (
    INFERENCE_STALLED_EXIT,
    MAX_STDERR_LINE_BYTES,
    MAX_STDERR_LINE_CHARS,
    MAX_STDERR_LINES,
    MAX_STDOUT_LINE_BYTES,
    ManagedRun,
    bootstrap_payload,
    default_command_factory,
    iter_bounded_lines,
    send_stdin_command,
    signal_name,
    terminate_process,
    worker_env,
)

LOG = logging.getLogger("streamfusion.worker.shared")


def scoped_command(entry: ManagedRun, command: dict[str, Any]) -> dict[str, Any]:
    if not entry.generation:
        return command
    return {
        "requestId": uuid4().hex,
        **command,
        "protocol": 1,
        "generation": entry.generation,
        "runId": entry.run_id,
        "sessionId": entry.session_id,
    }


@dataclass
class _Channel:
    entry: ManagedRun
    done: asyncio.Future[int]
    process_attempt: int | None = None


@dataclass
class _Generation:
    proc: asyncio.subprocess.Process
    generation: str = field(default_factory=lambda: uuid4().hex)
    channels: dict[str, _Channel] = field(default_factory=dict)
    stderr: deque[str] = field(default_factory=lambda: deque(maxlen=MAX_STDERR_LINES))
    monitor: asyncio.Task[None] | None = None


class SharedWorker:
    def __init__(
        self,
        settings: Settings,
        on_message: Callable[[ManagedRun, dict[str, Any]], None],
    ) -> None:
        self._settings = settings
        self._on_message = on_message
        self._lock = asyncio.Lock()
        self._current: _Generation | None = None
        self._restarts: deque[float] = deque(maxlen=settings.max_restarts + 1)

    async def shutdown(self) -> None:
        group = self._current
        if group and group.monitor and not group.monitor.done():
            await terminate_process(group.proc, grace_seconds=self._settings.stop_grace_seconds)
            await asyncio.wait_for(asyncio.shield(group.monitor), timeout=3)

    async def _read_stdout(self, group: _Generation) -> None:
        stream = group.proc.stdout
        assert stream is not None
        async for line in iter_bounded_lines(stream, max_line_bytes=MAX_STDOUT_LINE_BYTES):
            try:
                msg = json.loads(line)
            except ValueError:
                continue
            if not isinstance(msg, dict) or msg.get("protocol") != 1:
                continue
            if msg.get("generation") != group.generation or self._current is not group:
                continue
            channel = group.channels.get(str(msg.get("runId")))
            if not channel or channel.done.done():
                continue
            entry = channel.entry
            if entry.process is not group.proc or msg.get("sessionId") != entry.session_id:
                continue
            if msg.get("type") == "finished":
                code = msg.get("code")
                channel.done.set_result(code if isinstance(code, int) else 1)
            else:
                try:
                    self._on_message(entry, msg)
                except Exception as exc:
                    # A faulty run must not shut down the only reader for all channels.
                    LOG.error(
                        "Rejected worker message taskId=%s runId=%s error=%s",
                        entry.request.taskId,
                        entry.run_id,
                        type(exc).__name__,
                    )

    @staticmethod
    async def _read_stderr(group: _Generation) -> None:
        stream = group.proc.stderr
        assert stream is not None
        async for line in iter_bounded_lines(stream, max_line_bytes=MAX_STDERR_LINE_BYTES):
            group.stderr.append(redact(line.strip())[:MAX_STDERR_LINE_CHARS])

    async def _monitor(self, group: _Generation) -> None:
        proc = group.proc
        readers = [
            asyncio.create_task(self._read_stdout(group)),
            asyncio.create_task(self._read_stderr(group)),
        ]
        try:
            await proc.wait()
            try:
                await asyncio.wait_for(asyncio.gather(*readers), timeout=2)
            except (TimeoutError, OSError, ValueError):
                LOG.warning("Shared worker output incomplete pid=%s", proc.pid)
        finally:
            for reader in readers:
                reader.cancel()
            await asyncio.gather(*readers, return_exceptions=True)
            # Count a process failure once, even when all users have to restart.
            lost = [c for c in group.channels.values() if not c.done.done()]
            if lost:
                now = monotonic()
                while (
                    self._restarts
                    and now - self._restarts[0] > self._settings.restart_window_seconds
                ):
                    self._restarts.popleft()
                self._restarts.append(now)
                for channel in lost:
                    channel.process_attempt = len(self._restarts)
                    if proc.returncode == INFERENCE_STALLED_EXIT:
                        channel.entry.stalled = True
                        channel.entry.phase = RunPhase.STALLED.value
                    channel.entry.stderr_lines.extend(group.stderr)
                    channel.done.set_result(proc.returncode if proc.returncode is not None else 1)
            LOG.log(
                logging.WARNING if lost else logging.INFO,
                "Shared worker exited pid=%s generation=%s code=%s signal=%s affected=%s stderr=%s",
                proc.pid,
                group.generation,
                proc.returncode,
                signal_name(proc.returncode) or "-",
                len(lost),
                group.stderr[-1] if group.stderr else "-",
            )
            if self._current is group:
                self._current = None

    async def _attach(self, entry: ManagedRun) -> tuple[_Generation, _Channel] | None:
        async with self._lock:
            group = self._current
            if group and group.proc.returncode is not None:
                if group.monitor:
                    await asyncio.wait_for(asyncio.shield(group.monitor), timeout=3)
                group = None
            if entry.stop_requested:
                return None
            if group is None:
                proc = await asyncio.create_subprocess_exec(
                    *default_command_factory(entry.request),
                    stdin=asyncio.subprocess.PIPE,
                    stdout=asyncio.subprocess.PIPE,
                    stderr=asyncio.subprocess.PIPE,
                    env=worker_env(),
                    creationflags=getattr(subprocess, "CREATE_NO_WINDOW", 0),
                )
                group = self._current = _Generation(proc)
                group.monitor = asyncio.create_task(self._monitor(group), name=f"worker-{proc.pid}")
            entry.process = group.proc
            entry.generation = group.generation
            entry.session_id = uuid4().hex
            entry.pid = group.proc.pid
            entry.last_healthy_mono = monotonic()
            channel = _Channel(entry, asyncio.get_running_loop().create_future())
            group.channels[entry.run_id] = channel
            if not entry.stop_requested:
                entry.transition(
                    RunState.CONNECTING, RunPhase.SPAWNED, reason_code=None, message=None
                )
            return group, channel

    async def _detach(self, group: _Generation, channel: _Channel) -> None:
        entry = channel.entry
        entry.process = None
        entry.generation = entry.session_id = None
        entry.pid = None
        for _, ack in entry.pending_controls.values():
            if not ack.done():
                ack.set_result(False)
        async with self._lock:
            group.channels.pop(entry.run_id, None)
            if group.channels or group is not self._current:
                return
            # No users left. Close the command pipe and wait for pool cleanup before swapping.
            if group.proc.stdin is not None:
                group.proc.stdin.close()
            if group.monitor:
                try:
                    # Native providers may take several seconds to release their device context.
                    await asyncio.wait_for(
                        asyncio.shield(group.monitor),
                        timeout=self._settings.stop_grace_seconds,
                    )
                except TimeoutError:
                    await terminate_process(group.proc, grace_seconds=1)
                    await asyncio.wait_for(asyncio.shield(group.monitor), timeout=3)

    async def execute(self, entry: ManagedRun) -> tuple[int, bool, int | None]:
        """Wait for just this pipeline, or for a process loss shared by all its pipelines."""
        attached = await self._attach(entry)
        if attached is None:
            return 0, True, None
        group, channel = attached
        proc = group.proc
        try:
            if entry.stop_requested:
                return 0, True, None
            payload = bootstrap_payload(entry, self._settings)
            deadline = entry.request.leaseExpiresAt
            payload.update(
                type="start",
                leaseExpiresAt=deadline.isoformat() if deadline else None,
                previewEnabled=bool(entry.preview_viewers)
                and parse_preview_config(entry.request.spec)[0] == PreviewMode.ON_DEMAND,
            )
            sent = await send_stdin_command(proc, scoped_command(entry, payload))
            if not sent:
                # Delivery is uncertain. The child must not keep processing an orphaned run.
                await terminate_process(proc, grace_seconds=self._settings.stop_grace_seconds)
                code = await asyncio.wait_for(asyncio.shield(channel.done), timeout=3)
                return code, False, channel.process_attempt
            LOG.info(
                "Worker session taskId=%s runId=%s pid=%s generation=%s",
                entry.request.taskId,
                entry.run_id,
                entry.pid,
                group.generation,
            )
            stop = asyncio.create_task(entry.stop_event.wait())
            try:
                await asyncio.wait((channel.done, stop), return_when=asyncio.FIRST_COMPLETED)
                if not channel.done.done():
                    await send_stdin_command(proc, scoped_command(entry, {"type": "stop"}))
                    try:
                        # PyAV has bounded open/read calls which can outlast the HTTP stop grace.
                        await asyncio.wait_for(
                            asyncio.shield(channel.done),
                            timeout=max(20, self._settings.stop_grace_seconds),
                        )
                    except TimeoutError:
                        LOG.error(
                            "Worker unresponsive to stop runId=%s pid=%s", entry.run_id, proc.pid
                        )
                        await terminate_process(
                            proc, grace_seconds=self._settings.stop_grace_seconds
                        )
                code = await asyncio.wait_for(asyncio.shield(channel.done), timeout=3)
                return code, True, channel.process_attempt
            finally:
                stop.cancel()
        finally:
            await self._detach(group, channel)
