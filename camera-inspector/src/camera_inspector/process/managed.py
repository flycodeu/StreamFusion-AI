"""Bounded child processes; Windows job containment is established during creation.

Linux process groups require an externally supervised systemd/cgroup deployment.
They do not provide Windows job kill-on-parent-close semantics by themselves.
"""

from __future__ import annotations

import math
import os
import re
import signal
import subprocess
import threading
import time
from collections.abc import Mapping, Sequence
from dataclasses import dataclass
from pathlib import Path
from typing import IO

from camera_inspector.errors import InspectionError
from camera_inspector.process.pipes import ProcessPipe
from camera_inspector.process.windows import WindowsProcess

_ENV_KEYS = frozenset({"SYSTEMROOT", "WINDIR", "PATH", "TEMP", "TMP", "LANG", "LC_ALL"})
_STDERR_BYTES = 16 * 1024
_STDERR_LINE_BYTES = 2048
_SPAWN_LOCK = threading.Lock()
_URL = re.compile(r"(?i)\b[a-z][a-z0-9+.-]*://[^\s]+")
_AUTH = re.compile(r"(?i)\b(?:authorization|proxy-authorization)\s*[:=][^\r\n]*")
_SECRET = re.compile(
    r"(?i)\b(?:token|access_token|api[_-]?key|password|secret)[\"']?\s*[:=]\s*"
    r"(?:\"[^\"\r\n]*\"|'[^'\r\n]*'|[^\s,}]+)"
)
_USERINFO = re.compile(r"[^\s:/]+:[^\s@]+@[^\s]+")


def _environment(overrides: Mapping[str, str] | None) -> dict[str, str]:
    result = {key.upper(): value for key, value in os.environ.items() if key.upper() in _ENV_KEYS}
    for key, value in (overrides or {}).items():
        if key.upper() not in _ENV_KEYS or "\0" in value:
            raise InspectionError("PROCESS_ENV_NOT_ALLOWED", 422)
        result[key.upper()] = value
    return result


def _seconds(value: float) -> float:
    if not math.isfinite(value) or not 0 <= value <= 300:
        raise ValueError("process timeout must be between 0 and 300 seconds")
    return value


def join_readers(threads: list[threading.Thread], seconds: float) -> bool:
    deadline = time.monotonic() + seconds
    for thread in threads:
        if thread.ident is not None:
            thread.join(timeout=max(0, deadline - time.monotonic()))
    return not any(thread.is_alive() for thread in threads)


def _redact(data: bytes | bytearray) -> bytes:
    text = data.decode("utf-8", errors="replace")
    text = _AUTH.sub("[redacted-auth]", text)
    text = _URL.sub("[redacted-url]", text)
    text = _USERINFO.sub("[redacted-userinfo]", text)
    return _SECRET.sub("[redacted-secret]", text).encode("utf-8")


@dataclass(frozen=True)
class ProcessExit:
    returncode: int | None
    signal: int | None
    stage: str
    stderr_tail: str
    cleanup_confirmed: bool


class ManagedProcess:
    """Caller drains both output pipes continuously and owns FFmpeg's optional q request.

    stop() confirms the Windows job is empty. On externally supervised Linux it
    confirms only this process group; external cgroup cleanup remains a deployment duty.
    """

    def __init__(
        self,
        args: Sequence[str],
        *,
        cwd: Path | None = None,
        env: Mapping[str, str] | None = None,
        external_supervision: bool = False,
    ) -> None:
        if isinstance(args, (str, bytes)) or not args or len(args) > 256:
            raise InspectionError("INVALID_PROCESS_ARGUMENTS", 422)
        if not Path(args[0]).is_absolute() or any("\0" in arg for arg in args):
            raise InspectionError("INVALID_PROCESS_ARGUMENTS", 422)
        environment = _environment(env)
        self._windows: WindowsProcess | None = None
        self._posix: subprocess.Popen[bytes] | None = None
        self._stage = "CREATED"
        self._stderr = bytearray()
        self._pending = bytearray()
        self._discarding_line = False
        self._stderr_lock = threading.Lock()
        self._closed = False
        self._last_code: int | None = None
        self._cleanup_confirmed = False
        try:
            if os.name == "nt":
                with _SPAWN_LOCK:
                    self._windows = WindowsProcess(args, cwd, environment)
                self.pid = self._windows.pid
                self.stdin, self.stdout, self.stderr = (
                    self._windows.stdin,
                    self._windows.stdout,
                    self._windows.stderr,
                )
            else:
                if not external_supervision:
                    raise InspectionError("EXTERNAL_PROCESS_SUPERVISION_REQUIRED", 422)
                self._posix = subprocess.Popen(
                    args,
                    cwd=cwd,
                    env=environment,
                    stdin=subprocess.PIPE,
                    stdout=subprocess.PIPE,
                    stderr=subprocess.PIPE,
                    close_fds=True,
                    start_new_session=True,
                    shell=False,
                    bufsize=0,
                )
                self.pid = self._posix.pid
                assert self._posix.stdin and self._posix.stdout and self._posix.stderr
                wrapped: list[IO[bytes]] = []
                try:
                    for original, mode in (
                        (self._posix.stdin, "wb"),
                        (self._posix.stdout, "rb"),
                        (self._posix.stderr, "rb"),
                    ):
                        wrapped.append(ProcessPipe(os.dup(original.fileno()), mode))
                        original.close()
                except OSError:
                    for stream in wrapped:
                        stream.close()
                    try:
                        getattr(os, "killpg")(self._posix.pid, getattr(signal, "SIGKILL"))
                    except ProcessLookupError:
                        pass
                    self._posix.wait(timeout=1)
                    raise
                self.stdin, self.stdout, self.stderr = wrapped
        except OSError:
            raise InspectionError("PROCESS_START_FAILED", 503) from None

    def mark_stage(self, stage: str) -> None:
        if re.fullmatch(r"[A-Z][A-Z0-9_]{0,63}", stage) is None:
            raise ValueError("invalid process stage")
        self._stage = stage

    def record_stderr(self, data: bytes) -> None:
        # Keep complete bounded lines before redaction, including URLs split across reads.
        with self._stderr_lock:
            offset = 0
            while offset < len(data):
                newline = data.find(b"\n", offset)
                end = len(data) if newline < 0 else newline + 1
                if not self._discarding_line:
                    if len(self._pending) + end - offset > _STDERR_LINE_BYTES:
                        self._pending.clear()
                        self._discarding_line = True
                    else:
                        self._pending.extend(data[offset:end])
                if newline >= 0:
                    line = (
                        b"[stderr line omitted]\n"
                        if self._discarding_line
                        else _redact(self._pending)
                    )
                    self._stderr.extend(line)
                    del self._stderr[:-_STDERR_BYTES]
                    self._pending.clear()
                    self._discarding_line = False
                offset = end

    @property
    def stderr_tail(self) -> str:
        with self._stderr_lock:
            pending = b"[stderr line omitted]" if self._discarding_line else _redact(self._pending)
            # Ignore a split UTF-8 character at the tail boundary to preserve the byte cap.
            return (bytes(self._stderr) + pending)[-_STDERR_BYTES:].decode("utf-8", errors="ignore")

    def poll(self) -> int | None:
        if self._closed:
            return self._last_code
        if self._windows is not None:
            self._last_code = self._windows.poll()
        else:
            assert self._posix is not None
            self._last_code = self._posix.poll()
        return self._last_code

    def set_cpu_limit(self, percent: int) -> None:
        if isinstance(percent, bool) or not isinstance(percent, int) or not 1 <= percent <= 100:
            raise ValueError("CPU percent must be an integer from 1 to 100")
        if self._windows is None or self._closed:
            raise InspectionError("PROCESS_CPU_LIMIT_UNAVAILABLE", 422)
        try:
            self._windows.set_cpu_limit(percent)
        except OSError:
            raise InspectionError("PROCESS_CPU_LIMIT_FAILED", 503) from None

    def wait(self, timeout: float) -> int:
        deadline = time.monotonic() + _seconds(timeout)
        while True:
            result = self.poll()
            if result is not None:
                return result
            if time.monotonic() >= deadline:
                raise TimeoutError("PROCESS_WAIT_TIMEOUT")
            time.sleep(min(0.01, max(0, deadline - time.monotonic())))

    def _tree_empty(self) -> bool:
        if self._windows is not None:
            return self._windows.tree_empty()
        try:
            getattr(os, "killpg")(self.pid, 0)
            return False
        except ProcessLookupError:
            return True

    def _wait_tree(self, timeout: float) -> bool:
        deadline = time.monotonic() + timeout
        while True:
            if self.poll() is not None and self._tree_empty():
                return True
            if time.monotonic() >= deadline:
                return False
            time.sleep(min(0.01, max(0, deadline - time.monotonic())))

    def stop(self, grace_seconds: float = 2, kill_seconds: float = 2) -> ProcessExit:
        _seconds(grace_seconds)
        _seconds(kill_seconds)
        if self._closed or self._cleanup_confirmed:
            return self._exit_result()
        confirmed = False
        try:
            if self._windows is not None:
                self._windows.prepare_stop()
                self._windows.terminate()
            else:
                try:
                    getattr(os, "killpg")(self.pid, signal.SIGTERM)
                except ProcessLookupError:
                    pass
            confirmed = self._wait_tree(grace_seconds)
            if not confirmed:
                if self._windows is not None:
                    self._windows.prepare_stop()
                    self._windows.kill_tree()
                else:
                    try:
                        getattr(os, "killpg")(self.pid, getattr(signal, "SIGKILL"))
                    except ProcessLookupError:
                        pass
                confirmed = self._wait_tree(kill_seconds)
            self.poll()
        except OSError:
            confirmed = False
        self._cleanup_confirmed = confirmed
        return self._exit_result()

    def _exit_result(self) -> ProcessExit:
        return ProcessExit(
            self._last_code,
            -self._last_code if self._last_code is not None and self._last_code < 0 else None,
            self._stage,
            self.stderr_tail,
            self._cleanup_confirmed,
        )

    def close(self) -> None:
        """Close after stop and joining pipe readers; never add another cleanup wait."""
        if self._closed:
            return
        if not self._cleanup_confirmed:
            self.stop(grace_seconds=0, kill_seconds=0)
        if self._windows is not None:
            self._windows.close()
        for stream in (self.stdin, self.stdout, self.stderr):
            stream.close()
        self._closed = True
