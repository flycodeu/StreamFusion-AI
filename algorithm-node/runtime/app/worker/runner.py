"""Isolated worker subprocess entrypoint.

Receives frozen run configuration and ephemeral streamUrl over UTF-8 stdin JSON lines
(never argv or disk), delegates real media streams to ``app.worker.pipeline.run_media_pipeline``
(falling back to skeleton lifecycle heartbeats only when invoked without ``streamUrl``), emits
bounded JSON-lines heartbeats/events over UTF-8 stdout, and exits cleanly on SIGTERM/SIGINT or
stdin stop.
"""

from __future__ import annotations

import json
import os
import selectors
import signal
import sys
import threading
from datetime import UTC, datetime
from typing import TYPE_CHECKING, Any

from app.core.enums import RunPhase, RunState
from app.core.time_utils import utc_now_iso
from app.worker.pipeline import resize_for_inference as _resize_for_inference
from app.worker.pipeline import run_media_pipeline
from app.worker.spec_models import WorkerControlCommand

if TYPE_CHECKING:
    pass

MAX_CONTROL_LINE_BYTES = 512 * 1024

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


def _emit(payload: dict[str, Any]) -> None:
    line = json.dumps(payload, ensure_ascii=False) + "\n"
    sys.stdout.buffer.write(line.encode("utf-8"))
    sys.stdout.buffer.flush()


def _in_observation_window(windows: list[dict[str, Any]], now: datetime) -> bool:
    if not windows:
        return False
    for window in windows:
        start_raw = window.get("start")
        end_raw = window.get("end")
        if not isinstance(start_raw, str) or not isinstance(end_raw, str):
            continue
        try:
            start = datetime.fromisoformat(start_raw.replace("Z", "+00:00"))
            end = datetime.fromisoformat(end_raw.replace("Z", "+00:00"))
        except ValueError:
            continue
        if start.tzinfo is None or end.tzinfo is None:
            continue
        if start <= now < end:
            return True
    return False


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
    windows_state: list[dict[str, Any]],
    interval: float,
) -> int:
    while not stop_event.is_set():
        now_dt = datetime.now(UTC)
        now_str = _utc_now(now_dt)
        with windows_lock:
            current_windows = list(windows_state)
        observing = _in_observation_window(current_windows, now_dt)
        _emit(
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
    windows_state: list[dict[str, Any]],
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


def main() -> int:
    _configure_utf8_stdio()
    stop_event = threading.Event()
    windows_lock = threading.Lock()

    def _handle_stop(_signum: int, _frame: object) -> None:
        stop_event.set()

    signal.signal(signal.SIGTERM, _handle_stop)
    signal.signal(signal.SIGINT, _handle_stop)

    stdin_buf = bytearray()
    try:
        raw_line = _read_stdin_line_utf8(stdin_buf)
    except ValueError as exc:
        sys.stderr.write(f"invalid worker payload: {exc}\n")
        return 2

    if not raw_line:
        sys.stderr.write("worker bootstrap payload missing on stdin\n")
        return 2

    try:
        payload = json.loads(raw_line)
        if not isinstance(payload, dict):
            raise ValueError("bootstrap payload must be a JSON object")
        spec, interval, initial_windows = _validate_payload(payload)
    except ValueError as exc:
        sys.stderr.write(f"invalid worker payload: {exc}\n")
        return 2

    windows_state: list[dict[str, Any]] = list(initial_windows)
    preview_lock = threading.Lock()
    preview_state: dict[str, Any] = {
        "enabled": None,
        "pushBaseUrl": None,
        "ffmpegBin": None,
        "publisher": None,
    }

    def _control_reader() -> None:
        while not stop_event.is_set():
            try:
                line = _read_stdin_line_utf8(stdin_buf, stop_event=stop_event)
            except (OSError, ValueError):
                break
            if not line:
                break
            try:
                cmd = WorkerControlCommand.model_validate(json.loads(line))
            except ValueError:
                continue
            if cmd.type == "stop":
                stop_event.set()
                break
            if cmd.type == "windows" and isinstance(cmd.windows, list):
                next_windows = [w for w in cmd.windows if isinstance(w, dict)]
                with windows_lock:
                    windows_state[:] = next_windows
            elif cmd.type == "preview" and cmd.enabled is not None:
                enabled = cmd.enabled
                push_url = cmd.pushBaseUrl
                ffmpeg_bin = cmd.ffmpegBin
                with preview_lock:
                    preview_state["enabled"] = enabled
                    if isinstance(push_url, str) and push_url.strip():
                        preview_state["pushBaseUrl"] = push_url.strip()
                    if isinstance(ffmpeg_bin, str) and ffmpeg_bin.strip():
                        preview_state["ffmpegBin"] = ffmpeg_bin.strip()
                    pub = preview_state.get("publisher")
                    resolved_push = preview_state.get("pushBaseUrl")
                    resolved_ffmpeg = preview_state.get("ffmpegBin")
                if pub is not None:
                    pub.set_enabled(
                        enabled,
                        push_base_url=resolved_push if isinstance(resolved_push, str) else None,
                        ffmpeg_bin=resolved_ffmpeg if isinstance(resolved_ffmpeg, str) else None,
                    )

    reader = threading.Thread(target=_control_reader, name="worker-stdin-ctrl", daemon=True)
    reader.start()

    # Ephemeral streamUrl stays strictly in memory and is never printed or written to disk.
    has_stream = bool(isinstance(payload.get("streamUrl"), str) and payload["streamUrl"].strip())
    _emit(
        {
            "type": "status",
            "state": RunState.CONNECTING.value,
            "phase": (
                RunPhase.CONNECTING_SOURCE if has_stream else RunPhase.PREPARING_PIPELINE
            ).value,
            "at": _utc_now(),
        }
    )

    if has_stream:
        return _run_media_pipeline(
            payload,
            spec,
            stop_event,
            windows_lock,
            windows_state,
            interval,
            preview_lock=preview_lock,
            preview_state=preview_state,
        )
    return _run_skeleton_loop(stop_event, windows_lock, windows_state, interval)


if __name__ == "__main__":
    raise SystemExit(main())
