"""Isolated worker subprocess entrypoint.

Receives frozen run configuration and ephemeral streamUrl over UTF-8 stdin JSON lines
(never argv or disk), emits bounded JSON-lines lifecycle heartbeats over UTF-8 stdout,
accepts live window refreshes or graceful stop commands over stdin, and exits cleanly
on SIGTERM/SIGINT.
"""

from __future__ import annotations

import json
import signal
import sys
import threading
from datetime import UTC, datetime
from typing import Any

MAX_CONTROL_LINE_BYTES = 512 * 1024


def _utc_now() -> str:
    return datetime.now(UTC).isoformat().replace("+00:00", "Z")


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
        if start <= now <= end:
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


def _read_stdin_line_utf8() -> str:
    raw = sys.stdin.buffer.readline(MAX_CONTROL_LINE_BYTES + 1)
    if not raw:
        return ""
    if len(raw) > MAX_CONTROL_LINE_BYTES:
        raise ValueError("bootstrap payload exceeds size limit")
    return raw.decode("utf-8", errors="replace")


def main() -> int:
    _configure_utf8_stdio()
    stop_event = threading.Event()
    windows_lock = threading.Lock()

    def _handle_stop(_signum: int, _frame: object) -> None:
        stop_event.set()

    signal.signal(signal.SIGTERM, _handle_stop)
    signal.signal(signal.SIGINT, _handle_stop)

    try:
        raw_line = _read_stdin_line_utf8()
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
        _spec, interval, initial_windows = _validate_payload(payload)
    except ValueError as exc:
        sys.stderr.write(f"invalid worker payload: {exc}\n")
        return 2

    windows_state: list[dict[str, Any]] = list(initial_windows)

    def _control_reader() -> None:
        while not stop_event.is_set():
            try:
                line = _read_stdin_line_utf8()
            except (OSError, ValueError):
                break
            if not line:
                break
            try:
                cmd = json.loads(line)
            except ValueError:
                continue
            if not isinstance(cmd, dict):
                continue
            cmd_type = cmd.get("type")
            if cmd_type == "stop":
                stop_event.set()
                break
            if cmd_type == "windows" and isinstance(cmd.get("windows"), list):
                next_windows = [w for w in cmd["windows"] if isinstance(w, dict)]
                with windows_lock:
                    windows_state[:] = next_windows

    reader = threading.Thread(target=_control_reader, name="worker-stdin-ctrl", daemon=True)
    reader.start()

    # Ephemeral streamUrl stays strictly in memory and is never printed or written to disk.
    has_stream = bool(payload.get("streamUrl"))
    _emit(
        {
            "type": "status",
            "state": "CONNECTING",
            "phase": "CONNECTING_SOURCE" if has_stream else "PREPARING_PIPELINE",
            "at": _utc_now(),
        }
    )

    while not stop_event.is_set():
        now_dt = datetime.now(UTC)
        now_str = now_dt.isoformat().replace("+00:00", "Z")
        with windows_lock:
            current_windows = list(windows_state)
        observing = _in_observation_window(current_windows, now_dt)
        _emit(
            {
                "type": "heartbeat",
                "state": "RUNNING",
                "phase": "OBSERVING" if observing else "IDLE_WINDOW",
                "at": now_str,
                "lastHealthyAt": now_str,
            }
        )
        stop_event.wait(interval)

    return 0


if __name__ == "__main__":
    raise SystemExit(main())
