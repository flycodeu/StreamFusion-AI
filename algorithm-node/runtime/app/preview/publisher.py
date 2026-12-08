"""Non-blocking FFmpeg RTSP H.264 publisher for live preview via ZLMediaKit."""

from __future__ import annotations

import logging
import os
import shutil
import subprocess
import threading
import time
from collections.abc import Callable
from dataclasses import dataclass
from typing import Any

import numpy as np
from numpy.typing import NDArray
from PIL import Image, ImageOps

from app.inference.types import DrawPrimitive
from app.rendering.drawer import render_annotated_rgb

LOG = logging.getLogger("streamfusion.runtime.preview")

_VALID_MODES = frozenset({"OFF", "ON_DEMAND", "ALWAYS"})
_MAX_BACKOFF_SECONDS = 30.0


def _even_dim(value: int, *, minimum: int) -> int:
    clamped = max(minimum, int(value))
    return clamped if clamped % 2 == 0 else clamped - 1


def _fit_rgb_bytes(img: Image.Image, width: int, height: int) -> bytes:
    rgb = img.convert("RGB") if img.mode != "RGB" else img
    padded = ImageOps.pad(
        rgb,
        (width, height),
        method=Image.Resampling.BILINEAR,
        color=(15, 23, 42),
    )
    return padded.tobytes()


def _bitrate_for_size(width: int, height: int) -> str:
    pixels = width * height
    if pixels <= 640 * 360:
        return "900k"
    if pixels <= 1280 * 720:
        return "1800k"
    return "3200k"


def build_ffmpeg_push_command(
    *,
    ffmpeg_bin: str,
    width: int,
    height: int,
    output_fps: float,
    push_url: str,
) -> list[str]:
    """Build a WebRTC-compatible zero-B-frame H.264 Baseline RTSP push command."""
    gop = str(max(10, int(round(output_fps))))
    return [
        ffmpeg_bin,
        "-hide_banner",
        "-loglevel",
        "error",
        "-f",
        "rawvideo",
        "-pix_fmt",
        "rgb24",
        "-s",
        f"{width}x{height}",
        "-r",
        f"{output_fps:g}",
        "-i",
        "pipe:0",
        "-an",
        "-c:v",
        "libx264",
        "-preset",
        "ultrafast",
        "-tune",
        "zerolatency",
        "-profile:v",
        "baseline",
        "-pix_fmt",
        "yuv420p",
        "-g",
        gop,
        "-keyint_min",
        gop,
        "-bf",
        "0",
        "-b:v",
        _bitrate_for_size(width, height),
        "-f",
        "rtsp",
        "-rtsp_transport",
        "tcp",
        push_url,
    ]


def _default_spawn_ffmpeg(cmd: list[str]) -> Any:
    return subprocess.Popen(
        cmd,
        stdin=subprocess.PIPE,
        stdout=subprocess.DEVNULL,
        stderr=subprocess.DEVNULL,
        creationflags=getattr(subprocess, "CREATE_NO_WINDOW", 0),
    )


class _FfmpegPushChannel:
    """Manages one FFmpeg RTSP push child process with bounded backoff."""

    def __init__(self, stream_suffix: str) -> None:
        self.stream_suffix = stream_suffix
        self.proc: Any = None
        self.started_mono: float = 0.0
        self.fail_count: int = 0
        self.next_retry_mono: float = 0.0

    def reset_backoff(self) -> None:
        self.fail_count = 0
        self.next_retry_mono = 0.0

    def write(
        self,
        frame_bytes: bytes,
        *,
        run_id: str,
        push_base_url: str,
        ffmpeg_bin: str,
        width: int,
        height: int,
        output_fps: float,
        process_factory: Callable[[list[str]], Any],
    ) -> None:
        now = time.monotonic()
        if self.proc is not None and self.proc.poll() is not None:
            self._handle_exit(now)

        if self.proc is None:
            if now < self.next_retry_mono:
                return
            url = f"{push_base_url.rstrip('/')}/{run_id}{self.stream_suffix}"
            cmd = build_ffmpeg_push_command(
                ffmpeg_bin=ffmpeg_bin,
                width=width,
                height=height,
                output_fps=output_fps,
                push_url=url,
            )
            try:
                self.proc = process_factory(cmd)
                self.started_mono = now
            except OSError as exc:
                LOG.warning("Failed to spawn FFmpeg preview push url=%s err=%s", url, exc)
                self.proc = None
                self._record_failure(now)
                return

        stdin = getattr(self.proc, "stdin", None)
        if stdin is None:
            self._handle_exit(now)
            return
        try:
            stdin.write(frame_bytes)
            stdin.flush()
        except (BrokenPipeError, OSError, ValueError):
            self._handle_exit(now)

    def _record_failure(self, now: float) -> None:
        self.fail_count += 1
        backoff = min(_MAX_BACKOFF_SECONDS, float(2 ** min(5, max(0, self.fail_count - 1))))
        self.next_retry_mono = now + backoff

    def _handle_exit(self, now: float) -> None:
        running_for = now - self.started_mono if self.started_mono else 0.0
        self.stop()
        if running_for > 10.0:
            self.fail_count = 0
        self._record_failure(now)

    def stop(self) -> None:
        proc = self.proc
        self.proc = None
        if proc is None:
            return
        stdin = getattr(proc, "stdin", None)
        if stdin is not None:
            try:
                stdin.close()
            except OSError:
                pass
        try:
            if proc.poll() is None:
                proc.terminate()
                try:
                    proc.wait(timeout=2.0)
                except subprocess.TimeoutExpired:
                    proc.kill()
                    proc.wait(timeout=1.0)
        except OSError:
            pass


@dataclass(slots=True)
class _PreviewSlot:
    frame_rgb: NDArray[np.uint8]
    primitives: tuple[DrawPrimitive, ...]
    regions: tuple[dict[str, Any], ...]


class PreviewPublisher:
    """Bounded 1-slot preview publisher pushing H.264 RTSP via FFmpeg to ZLMediaKit."""

    def __init__(
        self,
        *,
        run_id: str,
        mode: str = "OFF",
        width: int = 1280,
        height: int = 720,
        output_fps: float = 10.0,
        raw_enabled: bool = False,
        push_base_url: str | None = None,
        ffmpeg_bin: str | None = None,
        process_factory: Callable[[list[str]], Any] | None = None,
        max_repeat_seconds: float | None = None,
    ) -> None:
        normalized_mode = mode if mode in _VALID_MODES else "OFF"
        self._run_id = run_id
        self._mode = normalized_mode
        self._width = _even_dim(width, minimum=160)
        self._height = _even_dim(height, minimum=90)
        self._output_fps = max(0.5, min(30.0, float(output_fps)))
        self._min_interval_sec = 1.0 / self._output_fps
        default_repeat = max(3.0, min(10.0, 5.0 / max(self._output_fps, 0.5)))
        self._max_repeat_seconds = (
            max(0.05, float(max_repeat_seconds))
            if max_repeat_seconds is not None
            else default_repeat
        )
        self._raw_enabled = bool(raw_enabled)
        self._push_base_url = push_base_url.strip() if isinstance(push_base_url, str) else ""
        self._ffmpeg_bin = (
            ffmpeg_bin.strip()
            if isinstance(ffmpeg_bin, str) and ffmpeg_bin.strip()
            else (shutil.which("ffmpeg") or "ffmpeg")
        )
        self._process_factory = process_factory or _default_spawn_ffmpeg

        self._lock = threading.Lock()
        self._cond = threading.Condition(self._lock)
        self._enabled = normalized_mode == "ALWAYS"
        self._closed = False
        self._slot: _PreviewSlot | None = None
        self._last_submit_mono = 0.0

        self._annotated_ch = _FfmpegPushChannel("")
        self._raw_ch = _FfmpegPushChannel("_raw")
        self._stop_requested_by_toggle = False
        self._clear_frame_requested = False

        self._thread: threading.Thread | None = None
        if self._mode != "OFF":
            self._thread = threading.Thread(
                target=self._worker_loop,
                name=f"preview-zlm-{run_id[:8]}",
                daemon=True,
            )
            self._thread.start()

    @property
    def mode(self) -> str:
        return self._mode

    @property
    def output_size(self) -> tuple[int, int]:
        return self._width, self._height

    @property
    def is_enabled(self) -> bool:
        with self._lock:
            return not self._closed and self._enabled

    def is_due(self) -> bool:
        """Fast check so callers skip RGB conversion on throttled frames."""
        now_mono = time.monotonic()
        with self._lock:
            if self._closed or not self._enabled:
                return False
            if (
                self._last_submit_mono > 0.0
                and (now_mono - self._last_submit_mono) < self._min_interval_sec
            ):
                return False
            return True

    def set_enabled(
        self,
        enabled: bool,
        *,
        push_base_url: str | None = None,
        ffmpeg_bin: str | None = None,
    ) -> None:
        """Toggle RTSP preview push and optionally update push target/ffmpeg path."""
        if self._mode == "OFF":
            return
        with self._cond:
            if isinstance(push_base_url, str) and push_base_url.strip():
                self._push_base_url = push_base_url.strip()
            if isinstance(ffmpeg_bin, str) and ffmpeg_bin.strip():
                self._ffmpeg_bin = ffmpeg_bin.strip()
            if bool(enabled):
                self._annotated_ch.reset_backoff()
                self._raw_ch.reset_backoff()
            if self._mode == "ON_DEMAND":
                next_enabled = bool(enabled)
                if not next_enabled:
                    self._slot = None
                    self._stop_requested_by_toggle = True
                self._enabled = next_enabled
            self._cond.notify_all()

    def submit(
        self,
        frame_rgb: NDArray[np.uint8],
        primitives: list[DrawPrimitive] | tuple[DrawPrimitive, ...] = (),
        regions: list[dict[str, Any]] | tuple[dict[str, Any], ...] = (),
        *,
        force: bool = False,
    ) -> bool:
        """Queue the latest frame without blocking the inference loop."""
        now_mono = time.monotonic()
        with self._cond:
            if self._closed or not self._enabled:
                return False
            if (
                not force
                and self._last_submit_mono > 0.0
                and (now_mono - self._last_submit_mono) < self._min_interval_sec
            ):
                return False
            self._last_submit_mono = now_mono
            self._clear_frame_requested = False
            self._slot = _PreviewSlot(
                frame_rgb=np.ascontiguousarray(frame_rgb).copy(),
                primitives=tuple(primitives),
                regions=tuple(regions),
            )
            self._cond.notify_all()
            return True

    def clear_frame(self) -> None:
        """Clear any buffered preview frame so stale images stop repeating on outages."""
        with self._cond:
            if self._closed:
                return
            self._slot = None
            self._clear_frame_requested = True
            self._last_submit_mono = 0.0
            self._cond.notify_all()

    def close(self) -> None:
        """Stop background encoder and terminate any FFmpeg push subprocesses."""
        with self._cond:
            if self._closed:
                return
            self._closed = True
            self._enabled = False
            self._slot = None
            self._cond.notify_all()
        if self._thread is not None:
            self._thread.join(timeout=3.0)
            self._thread = None
        self._stop_channels()

    def _stop_channels(self) -> None:
        self._annotated_ch.stop()
        self._raw_ch.stop()

    def _worker_loop(self) -> None:
        last_annotated_bytes: bytes | None = None
        last_raw_bytes: bytes | None = None
        last_frame_mono: float | None = None
        next_tick_mono = 0.0

        while True:
            with self._cond:
                while not self._closed:
                    if self._stop_requested_by_toggle or self._clear_frame_requested:
                        break
                    if self._slot is not None:
                        break
                    if self._enabled and last_annotated_bytes is not None and self._push_base_url:
                        now = time.monotonic()
                        remaining = next_tick_mono - now
                        if remaining <= 0.0:
                            break
                        self._cond.wait(timeout=min(remaining, 0.25))
                    else:
                        self._cond.wait(timeout=0.5)

                if self._closed:
                    self._stop_channels()
                    return

                stop_toggle = self._stop_requested_by_toggle
                self._stop_requested_by_toggle = False
                clear_requested = self._clear_frame_requested
                self._clear_frame_requested = False
                slot = self._slot
                self._slot = None
                enabled = self._enabled
                push_base = self._push_base_url
                ffmpeg_bin = self._ffmpeg_bin

            if stop_toggle or not enabled:
                self._stop_channels()
                last_annotated_bytes = None
                last_raw_bytes = None
                last_frame_mono = None
                continue

            if clear_requested:
                self._stop_channels()
                last_annotated_bytes = None
                last_raw_bytes = None
                last_frame_mono = None

            if not push_base:
                continue

            if slot is not None:
                try:
                    annotated_img = render_annotated_rgb(
                        slot.frame_rgb,
                        slot.primitives,
                        regions=slot.regions,
                    )
                    last_annotated_bytes = _fit_rgb_bytes(
                        annotated_img, self._width, self._height
                    )
                    if self._raw_enabled:
                        raw_img = Image.fromarray(slot.frame_rgb, mode="RGB")
                        last_raw_bytes = _fit_rgb_bytes(raw_img, self._width, self._height)
                    last_frame_mono = time.monotonic()
                except Exception:
                    continue
            elif (
                last_annotated_bytes is not None
                and last_frame_mono is not None
                and (time.monotonic() - last_frame_mono) > self._max_repeat_seconds
            ):
                # Stop pushing stale frames when source stalls without an explicit disconnect.
                self._stop_channels()
                last_annotated_bytes = None
                last_raw_bytes = None
                last_frame_mono = None
                continue

            if last_annotated_bytes is None:
                continue

            next_tick_mono = time.monotonic() + self._min_interval_sec
            self._annotated_ch.write(
                last_annotated_bytes,
                run_id=self._run_id,
                push_base_url=push_base,
                ffmpeg_bin=ffmpeg_bin,
                width=self._width,
                height=self._height,
                output_fps=self._output_fps,
                process_factory=self._process_factory,
            )
            if self._raw_enabled and last_raw_bytes is not None:
                self._raw_ch.write(
                    last_raw_bytes,
                    run_id=self._run_id,
                    push_base_url=push_base,
                    ffmpeg_bin=ffmpeg_bin,
                    width=self._width,
                    height=self._height,
                    output_fps=self._output_fps,
                    process_factory=self._process_factory,
                )


def runtime_env_has_ffmpeg(ffmpeg_bin: str | None) -> bool:
    candidate = ffmpeg_bin or shutil.which("ffmpeg")
    return bool(candidate and os.path.exists(candidate))
