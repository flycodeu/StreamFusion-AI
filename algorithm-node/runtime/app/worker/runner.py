"""One worker multiplexes bounded, run-scoped stdin controls and media threads."""

from __future__ import annotations

import json
import os
import selectors
import signal
import sys
import threading
from collections.abc import Callable
from datetime import UTC, datetime
from time import monotonic
from typing import Any

from app.core.enums import RunPhase, RunState
from app.core.time_utils import parse_window_pairs, utc_now_iso
from app.worker.model_pool import ModelPool
from app.worker.pipeline import resize_for_inference as _resize_for_inference
from app.worker.pipeline import run_media_pipeline
from app.worker.process_io import (
    INFERENCE_STALLED_EXIT,
    MAX_CONTROL_LINE_BYTES,
    MAX_STDOUT_LINE_BYTES,
)
from app.worker.spec_models import WorkerControlCommand

__all__ = ["_resize_for_inference", "_run_media_pipeline", "main"]


def _utc_now(dt: datetime | None = None) -> str:
    return utc_now_iso(dt)


def _configure_utf8_stdio() -> None:
    for stream in (sys.stdin, sys.stdout, sys.stderr):
        reconfigure = getattr(stream, "reconfigure", None)
        if callable(reconfigure):
            try:
                reconfigure(encoding="utf-8", errors="replace")
            except (OSError, ValueError):
                pass


_stdout_lock = threading.Lock()


def _emit(payload: dict[str, Any]) -> None:
    line = json.dumps(payload, ensure_ascii=False) + "\n"
    data = line.encode("utf-8")
    if len(data) > MAX_STDOUT_LINE_BYTES:
        sys.stderr.write("Worker message exceeded stdout size limit\n")
        return
    with _stdout_lock:
        sys.stdout.buffer.write(data)
        sys.stdout.buffer.flush()


def _validate_payload(
    payload: dict[str, Any],
) -> tuple[dict[str, Any], float, list[dict[str, Any]]]:
    spec = payload.get("spec")
    if not isinstance(spec, dict):
        raise ValueError("missing task spec")
    scenarios = spec.get("scenarios")
    if not isinstance(scenarios, list) or not scenarios:
        raise ValueError("task spec requires at least one scenario")
    raw_interval = payload.get("heartbeatSeconds", 2.0)
    interval = float(raw_interval) if isinstance(raw_interval, (int, float)) else 2.0
    interval = max(0.1, min(interval, 30.0))
    windows_raw = payload.get("windows")
    windows = (
        [w for w in windows_raw if isinstance(w, dict)] if isinstance(windows_raw, list) else []
    )
    return spec, interval, windows


def _wait_fd_readable(fd: int, stop_event: threading.Event) -> bool:
    """Wait until file descriptor has OS bytes or EOF without holding Python BufferedReader lock."""
    if sys.platform == "win32":
        import ctypes
        import msvcrt
        from ctypes import wintypes

        try:
            handle = msvcrt.get_osfhandle(fd)
        except (OSError, ValueError):
            return True
        kernel32 = ctypes.WinDLL("kernel32", use_last_error=True)
        if kernel32.GetFileType(wintypes.HANDLE(handle)) != 3:
            return not stop_event.is_set()
        avail = wintypes.DWORD()
        while not stop_event.is_set():
            if kernel32.PeekNamedPipe(
                wintypes.HANDLE(handle), None, 0, None, ctypes.byref(avail), None
            ):
                if avail.value > 0:
                    return True
                stop_event.wait(0.02)
                continue
            return True
        return False

    with selectors.DefaultSelector() as sel:
        try:
            sel.register(fd, selectors.EVENT_READ)
        except (OSError, ValueError, KeyError):
            return not stop_event.is_set()
        while not stop_event.is_set():
            if sel.select(timeout=0.05):
                return True
    return False


def _read_stdin_line_utf8(
    buf: bytearray,
    *,
    stop_event: threading.Event | None = None,
) -> str:
    nl = buf.find(b"\n")
    if nl != -1:
        if nl + 1 > MAX_CONTROL_LINE_BYTES:
            raise ValueError("control line exceeds size limit")
        raw = bytes(buf[: nl + 1])
        del buf[: nl + 1]
        return raw.decode("utf-8", errors="replace")

    try:
        fd = sys.stdin.fileno()
    except (OSError, ValueError):
        raw_fallback = sys.stdin.buffer.readline(MAX_CONTROL_LINE_BYTES + 1)
        if not raw_fallback:
            return ""
        if len(raw_fallback) > MAX_CONTROL_LINE_BYTES:
            raise ValueError("control line exceeds size limit") from None
        return raw_fallback.decode("utf-8", errors="replace")

    while True:
        if stop_event is not None and not _wait_fd_readable(fd, stop_event):
            return ""
        chunk = os.read(fd, 4096)
        if not chunk:
            if not buf:
                return ""
            if len(buf) > MAX_CONTROL_LINE_BYTES:
                raise ValueError("control line exceeds size limit")
            raw = bytes(buf)
            buf.clear()
            return raw.decode("utf-8", errors="replace")
        buf.extend(chunk)
        nl = buf.find(b"\n")
        if nl != -1:
            if nl + 1 > MAX_CONTROL_LINE_BYTES:
                raise ValueError("control line exceeds size limit")
            raw = bytes(buf[: nl + 1])
            del buf[: nl + 1]
            return raw.decode("utf-8", errors="replace")
        if len(buf) > MAX_CONTROL_LINE_BYTES:
            raise ValueError("control line exceeds size limit")


def _run_skeleton_loop(
    stop_event: threading.Event,
    windows_lock: threading.Lock,
    windows_state: list[tuple[datetime, datetime]],
    interval: float,
    emit: Callable[[dict[str, Any]], None],
) -> int:
    while not stop_event.is_set():
        now_dt = datetime.now(UTC)
        now_str = _utc_now(now_dt)
        with windows_lock:
            current_windows = list(windows_state)
        observing = any(start <= now_dt < end for start, end in current_windows)
        emit(
            {
                "type": "heartbeat",
                "state": RunState.RUNNING.value,
                "phase": (RunPhase.OBSERVING if observing else RunPhase.IDLE_WINDOW).value,
                "message": "skeleton mode (no streamUrl)",
                "at": now_str,
                "lastHealthyAt": now_str,
            }
        )
        stop_event.wait(interval)
    return 0


def _run_media_pipeline(
    payload: dict[str, Any],
    spec: dict[str, Any],
    stop_event: threading.Event,
    windows_lock: threading.Lock,
    windows_state: list[tuple[datetime, datetime]],
    interval: float,
    preview_lock: threading.Lock | None = None,
    preview_state: dict[str, Any] | None = None,
) -> int:
    return run_media_pipeline(
        payload,
        spec,
        stop_event,
        windows_lock,
        windows_state,
        interval,
        emit_fn=_emit,
        preview_lock=preview_lock,
        preview_state=preview_state,
    )


class _Run:
    """State owned by one incarnation of a run, never shared with other sources."""

    def __init__(self, payload: dict[str, Any]) -> None:
        self.identity = {k: payload[k] for k in ("protocol", "runId", "sessionId", "generation")}
        self.run_id = str(payload["runId"])
        self.stop = threading.Event()
        self.windows_lock = threading.Lock()
        self.spec, self.interval, windows = _validate_payload(payload)
        self.windows = parse_window_pairs(windows)
        self.preview_lock = threading.Lock()
        self.preview: dict[str, Any] = {
            "enabled": True if payload.get("previewEnabled") else None,
            "pushBaseUrl": None,
            "ffmpegBin": None,
            "publisher": None,
        }
        self.deadline = float("inf")
        self.next_sample = 0.0
        if payload.get("leaseExpiresAt"):
            self._renew(payload["leaseExpiresAt"])

    def authorized(self) -> bool:
        return monotonic() < self.deadline and not self.stop.is_set()

    def emit(self, msg: dict[str, Any]) -> None:
        _emit({**msg, **self.identity})

    def _renew(self, raw: str) -> None:
        deadline = datetime.fromisoformat(raw)
        self.deadline = monotonic() + (deadline - datetime.now(UTC)).total_seconds()
        if not self.authorized():
            self.stop.set()

    def run(self, payload: dict[str, Any], pool: ModelPool) -> int:
        if not self.authorized():
            return 0
        has_stream = bool(payload.get("streamUrl"))
        self.emit(
            {
                "type": "status",
                "state": RunState.CONNECTING.value,
                "phase": (
                    RunPhase.CONNECTING_SOURCE if has_stream else RunPhase.PREPARING_PIPELINE
                ).value,
                "at": _utc_now(),
            }
        )
        if not has_stream:
            return _run_skeleton_loop(
                self.stop,
                self.windows_lock,
                self.windows,
                self.interval,
                self.emit,
            )
        return run_media_pipeline(
            payload,
            self.spec,
            self.stop,
            self.windows_lock,
            self.windows,
            self.interval,
            emit_fn=self.emit,
            preview_lock=self.preview_lock,
            preview_state=self.preview,
            model_pool=pool,
            is_authorized=self.authorized,
        )

    def control(self, raw: dict[str, Any]) -> None:
        if not self.authorized():
            return
        if raw["type"] == "lease":
            self._renew(raw["leaseExpiresAt"])
            if self.authorized():
                self.emit({"type": "lease_applied", "requestId": raw["requestId"]})
            return
        cmd = WorkerControlCommand.model_validate(raw)
        if cmd.type == "stop":
            self.stop.set()
        elif cmd.type == "windows" and cmd.windows is not None:
            updated = parse_window_pairs(cmd.windows)
            with self.windows_lock:
                # A rolling grant starts at refresh time. Keep queued captures from
                # the same live interval, but never carry an old end into the new grant.
                now = datetime.now(UTC)
                for i, (start, end) in enumerate(updated):
                    if not start <= now < end:
                        continue
                    for previous_start, previous_end in self.windows:
                        if previous_start < start <= now < previous_end < end:
                            updated[i] = previous_start, end
                            break
                self.windows[:] = updated
            self.emit({"type": "windows_applied", "requestId": cmd.requestId})
        elif cmd.type == "preview" and cmd.enabled is not None:
            with self.preview_lock:
                self.preview["enabled"] = cmd.enabled
                if cmd.pushBaseUrl:
                    self.preview["pushBaseUrl"] = cmd.pushBaseUrl
                if cmd.ffmpegBin:
                    self.preview["ffmpegBin"] = cmd.ffmpegBin
                pub = self.preview.get("publisher")
                if pub is not None:
                    pub.set_enabled(
                        cmd.enabled,
                        push_base_url=self.preview["pushBaseUrl"],
                        ffmpeg_bin=self.preview["ffmpegBin"],
                    )
            self.emit({"type": "preview_applied", "requestId": cmd.requestId})


class _Worker:
    def __init__(self) -> None:
        self.pool = ModelPool()
        self.closed = threading.Event()
        self._generation: str | None = None
        self._lock = threading.Lock()
        self._runs: dict[str, _Run] = {}
        self._stall_timeout = 30.0

    def dispatch(self, msg: dict[str, Any]) -> None:
        if msg.get("protocol") != 1 or not msg.get("sessionId") or not msg.get("requestId"):
            return
        if not self._generation and msg["type"] == "start":
            self._generation = str(msg["generation"])
            self._stall_timeout = float(msg["runtimeConfig"]["stallTimeoutSeconds"])
        if msg.get("generation") != self._generation:
            return
        run_id = str(msg["runId"])
        with self._lock:
            current = self._runs.get(run_id)
            if msg["type"] == "start":
                if current is not None:
                    return
                try:
                    session = _Run(msg)
                except (TypeError, ValueError):
                    # Invalid input belongs to this channel, not the shared process.
                    identity = {k: msg[k] for k in ("protocol", "generation", "runId", "sessionId")}
                    _emit({**identity, "type": "finished", "code": 2})
                    return
                self._runs[run_id] = session
                threading.Thread(
                    target=self._execute,
                    args=(session, msg),
                    name=f"run-{run_id[:8]}",
                    daemon=True,
                ).start()
                return
        if current and msg["sessionId"] == current.identity["sessionId"]:
            try:
                current.control(msg)
            except (KeyError, TypeError, ValueError, OSError) as exc:
                # The caller will see the missing acknowledgement only for this request.
                sys.stderr.write(f"control runId={run_id} error={type(exc).__name__}\n")

    def _execute(self, session: _Run, payload: dict[str, Any]) -> None:
        code = 1
        try:
            code = session.run(payload, self.pool)
        except Exception as exc:
            sys.stderr.write(f"runId={session.run_id} error={type(exc).__name__}\n")
            session.emit({"type": "status", "message": f"pipeline error: {type(exc).__name__}"})
        finally:
            with self._lock:
                self._runs.pop(session.run_id, None)
            session.emit({"type": "finished", "code": code})

    def watch(self) -> None:
        while not self.closed.wait(0.1):
            with self._lock:
                sessions = tuple(self._runs.values())
            if self.pool.inference_stalled(self._stall_timeout):
                sys.stderr.write("Worker inference stalled beyond the configured timeout\n")
                sys.stderr.flush()
                # A wedged provider cannot be interrupted safely by a Python thread.
                os._exit(INFERENCE_STALLED_EXIT)
            now = monotonic()
            for session in sessions:
                if not session.authorized():
                    session.stop.set()
                elif now >= session.next_sample:
                    session.next_sample = now + session.interval
                    try:
                        sample = self.pool.metrics_for(session.run_id)
                    except Exception as exc:
                        # A bad snapshot must not disable lease checks for other runs.
                        sys.stderr.write(f"metrics runId={session.run_id} {type(exc).__name__}\n")
                        continue
                    if sample:
                        session.emit(sample)

    def close(self) -> None:
        self.closed.set()
        with self._lock:
            for session in self._runs.values():
                session.stop.set()
        self.pool.close()


def main() -> int:
    _configure_utf8_stdio()
    worker = _Worker()

    def _handle_stop(_signum: int, _frame: object) -> None:
        worker.closed.set()

    signal.signal(signal.SIGTERM, _handle_stop)
    signal.signal(signal.SIGINT, _handle_stop)
    threading.Thread(target=worker.watch, name="worker-monitor", daemon=True).start()
    buffer = bytearray()
    try:
        while not worker.closed.is_set():
            line = _read_stdin_line_utf8(buffer, stop_event=worker.closed)
            if not line:
                break
            msg = json.loads(line)
            if isinstance(msg, dict):
                worker.dispatch(msg)
    except (ValueError, OSError, KeyError, TypeError):
        sys.stderr.write("Worker control stream invalid or closed\n")
        return 1
    finally:
        worker.close()
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
