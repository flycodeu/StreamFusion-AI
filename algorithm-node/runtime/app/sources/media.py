"""PyAV source reader for local files, streaming protocols and pinned HTTP media."""

from __future__ import annotations

import logging
import threading
from collections.abc import Callable, Iterator
from contextlib import ExitStack
from dataclasses import dataclass
from datetime import UTC, datetime
from time import monotonic, sleep
from typing import Any, Literal, Protocol
from urllib.parse import urlsplit
from uuid import uuid4

from app.decoding.decoder import DecodedFrame
from app.sources import HttpMediaError
from app.sources.pinned_http import PinnedHttp, is_pinned_http

LOG = logging.getLogger("streamfusion.runtime.source")

SourceState = Literal["CONNECTING", "RUNNING", "RECONNECTING", "DEGRADED", "STOPPED", "FAILED"]


@dataclass
class StreamHealth:
    source_session_id: str
    is_file: bool
    state: SourceState = "CONNECTING"
    packets_received: int = 0
    decoded_frames: int = 0
    reconnect_attempts: int = 0
    eof_reached: bool = False
    first_packet_at: datetime | None = None
    first_frame_at: datetime | None = None
    last_frame_at: datetime | None = None
    last_error: str | None = None


class MediaSource(Protocol):
    health: StreamHealth

    def open_session(self) -> Iterator[DecodedFrame]: ...

    def close(self) -> None: ...


class MediaSourceError(RuntimeError):
    """Opening or reading the source failed."""

    def __init__(
        self, message: str, *, reason: str = "SOURCE_DISCONNECTED", retry_standard: bool = False
    ) -> None:
        super().__init__(message)
        self.reason = reason
        self.retry_standard = retry_standard


def _reason(exc: Exception) -> str:
    return str(exc) if isinstance(exc, HttpMediaError) else type(exc).__name__


def is_file_source(url_or_path: str) -> bool:
    cleaned = url_or_path.strip()
    if not cleaned:
        return True
    parsed = urlsplit(cleaned)
    if parsed.scheme in {"", "file"}:
        return True
    # Windows drive letter like C:\... or D:/... regardless of current file existence.
    return len(parsed.scheme) == 1 and parsed.scheme.isalpha() and cleaned[1:2] == ":"


def is_rtsp_source(url: str) -> bool:
    return urlsplit(url.strip()).scheme in {"rtsp", "rtsps"}


def open_media(
    resources: ExitStack,
    url: str,
    open_timeout: float,
    read_timeout: float,
    *,
    fast_rtsp: bool = False,
) -> Any:
    """Use the same source, timeouts and transport for probes and long-running workers."""
    import av

    options: dict[str, str] = {}
    if not is_file_source(url):
        options = {
            "rw_timeout": str(int(read_timeout * 1_000_000)),
            "fflags": "nobuffer",
            "flags": "low_delay",
        }
        if is_rtsp_source(url):
            options["rtsp_transport"] = "tcp"
            options["stimeout"] = str(int(open_timeout * 1_000_000))
            if fast_rtsp:
                # Preserve a keyframe read during this session's short probe. Discarding
                # it can delay recovery by an entire keyframe interval.
                options.pop("fflags")
                options.update(analyzeduration="300000", probesize="262144")
    timeout = open_timeout, read_timeout
    if is_pinned_http(url):
        source = PinnedHttp(url, open_timeout, read_timeout)
        resources.callback(source.close)
        # Keep frames consumed during format probing. No native protocol fallback or
        # connection reuse: every playlist refresh and segment goes through our reader.
        options.pop("fflags")
        options.update(protocol_whitelist="none", http_persistent="0", http_multiple="0")
        # FLV streams can appear during probing. Keep transport options on the
        # container; per-stream options require a stream count known before probing.
        container = av.open(
            source,
            mode="r",
            format=source.format,
            container_options=options,
            io_open=source.child,
            timeout=timeout,
        )
    elif urlsplit(url).scheme in {"http", "https"}:
        container = av.open(url, container_options=options, timeout=timeout)
    else:
        container = av.open(url, options=options, timeout=timeout)
    resources.callback(container.close)
    return container


def _extract_raw_pts(raw_frame: Any, stream_time_base: float) -> float | None:
    if raw_frame.pts is None:
        return None
    if raw_frame.time_base is not None:
        return float(raw_frame.pts * raw_frame.time_base)
    return float(raw_frame.pts) * stream_time_base


class _MonotonicPtsNormalizer:
    """Converts stream PTS to monotonic session seconds, rebasing on resets or 33-bit wrap."""

    def __init__(self, *, rollback_threshold_sec: float = 1.0) -> None:
        self._rollback_threshold = max(0.25, float(rollback_threshold_sec))
        self.pts_origin: float | None = None
        self.pts_offset: float = 0.0
        self.last_raw_pts: float | None = None
        self.last_pts_sec: float = 0.0

    def next_pts(
        self,
        raw_pts: float | None,
        *,
        frame_index: int,
        fallback_step: float,
    ) -> float:
        if raw_pts is None:
            if frame_index == 0 and self.pts_origin is None:
                self.last_pts_sec = 0.0
                return 0.0
            self.last_pts_sec += fallback_step
            return self.last_pts_sec

        if self.pts_origin is None:
            self.pts_origin = raw_pts
            self.last_raw_pts = raw_pts
            self.last_pts_sec = 0.0
            return 0.0

        if self.last_raw_pts is not None and raw_pts < self.last_raw_pts - self._rollback_threshold:
            LOG.warning(
                "Media PTS reset/wrap detected (prev=%.3f next=%.3f); rebasing offset at %.3fs",
                self.last_raw_pts,
                raw_pts,
                self.last_pts_sec,
            )
            self.pts_offset = self.last_pts_sec + fallback_step
            self.pts_origin = raw_pts
            self.last_raw_pts = raw_pts
            self.last_pts_sec = self.pts_offset
            return self.last_pts_sec

        candidate = self.pts_offset + (raw_pts - self.pts_origin)
        pts_sec = max(self.last_pts_sec, candidate)
        if self.last_raw_pts is None or raw_pts > self.last_raw_pts:
            self.last_raw_pts = raw_pts
        self.last_pts_sec = pts_sec
        return pts_sec


class PyAvMediaSource:
    """Reads all compressed packets through PyAV's decoder so H.264/H.265 references stay intact."""

    def __init__(
        self,
        stream_url: str,
        *,
        open_timeout_sec: float = 8.0,
        read_timeout_sec: float = 8.0,
        fast_rtsp: bool = True,
        utc_now: Callable[[], datetime] | None = None,
    ) -> None:
        self._stream_url = stream_url
        self._open_timeout = max(1.0, open_timeout_sec)
        self._read_timeout = max(1.0, read_timeout_sec)
        self._utc_now = utc_now or (lambda: datetime.now(UTC))
        self._is_file = is_file_source(stream_url)
        self._rtsp = is_rtsp_source(stream_url)
        self._fast_rtsp = self._rtsp and fast_rtsp
        self._resources = ExitStack()
        self._closed = False
        self._pace_realtime = False
        self._pace_stop: threading.Event | None = None
        self.health = StreamHealth(source_session_id=str(uuid4()), is_file=self._is_file)

    def enable_realtime_pacing(self, stop_event: threading.Event | None = None) -> None:
        """Pace decoded file frames at 1x native PTS cadence so playback matches real time."""
        self._pace_realtime = True
        self._pace_stop = stop_event

    def _sleep_paced(self, seconds: float) -> None:
        deadline = monotonic() + seconds
        while not self._closed:
            if self._pace_stop is not None and self._pace_stop.is_set():
                return
            remaining = deadline - monotonic()
            if remaining <= 0.0:
                return
            step = min(remaining, 0.5)
            if self._pace_stop is not None:
                if self._pace_stop.wait(step):
                    return
            else:
                sleep(step)

    def open_session(self) -> Iterator[DecodedFrame]:
        session_id = str(uuid4())
        self.health = StreamHealth(source_session_id=session_id, is_file=self._is_file)
        try:
            container = open_media(
                self._resources,
                self._stream_url,
                self._open_timeout,
                self._read_timeout,
                fast_rtsp=self._fast_rtsp,
            )
        except Exception as exc:
            self._close_container()
            self.health.state = "FAILED"
            self.health.last_error = _reason(exc)
            raise MediaSourceError(
                f"failed to open media source: {self.health.last_error}",
                reason="SOURCE_OPEN_FAILED",
                # A missing publisher is not a probe failure. Keep fast mode for its return.
                retry_standard=self._fast_rtsp and isinstance(exc, ValueError),
            ) from None

        try:
            video_streams = container.streams.video
            if not video_streams:
                self.health.state = "FAILED"
                self.health.last_error = "NO_VIDEO_STREAM"
                raise RuntimeError("media source contains no video stream")
            video_stream = video_streams[0]
            # Frame threading buffers multiple decoded frames before the first delivery.
            video_stream.thread_type = "SLICE" if self._fast_rtsp else "AUTO"
            time_base = float(video_stream.time_base) if video_stream.time_base else (1.0 / 90000.0)
            avg_fps = float(video_stream.average_rate) if video_stream.average_rate else 25.0
            fallback_step = 1.0 / max(1.0, avg_fps)

            self.health.state = "RUNNING"
            frame_index = 0
            pts_norm = _MonotonicPtsNormalizer(rollback_threshold_sec=max(1.0, fallback_step * 4.0))
            wall_origin: float | None = None
            decode_deadline = monotonic() + self._read_timeout

            for packet in container.demux(video_stream):
                if self._closed:
                    break
                if packet.dts is None and packet.pts is None and packet.size == 0:
                    continue
                self.health.packets_received += 1
                if self.health.first_packet_at is None:
                    self.health.first_packet_at = self._utc_now()

                frames = video_stream.decode(packet)
                # A demux read timeout cannot detect a stream that keeps sending bad packets.
                if self._rtsp and not frames and monotonic() >= decode_deadline:
                    raise MediaSourceError(
                        "no decodable video frame",
                        reason="SOURCE_NO_FRAME",
                        retry_standard=self._fast_rtsp and not self.health.decoded_frames,
                    )
                for raw_frame in frames:
                    if self._closed:
                        break
                    raw_pts = _extract_raw_pts(raw_frame, time_base)
                    pts_sec = pts_norm.next_pts(
                        raw_pts,
                        frame_index=frame_index,
                        fallback_step=fallback_step,
                    )

                    if self._is_file and self._pace_realtime:
                        if wall_origin is None:
                            wall_origin = monotonic()
                        else:
                            delay = (wall_origin + pts_sec) - monotonic()
                            if delay > 0.0:
                                self._sleep_paced(delay)
                                if self._closed or (
                                    self._pace_stop is not None and self._pace_stop.is_set()
                                ):
                                    break

                    now_dt = self._utc_now()
                    decode_deadline = monotonic() + self._read_timeout
                    self.health.decoded_frames += 1
                    if self.health.first_frame_at is None:
                        self.health.first_frame_at = now_dt
                    self.health.last_frame_at = now_dt

                    yield DecodedFrame(
                        source_session_id=session_id,
                        frame_index=frame_index,
                        pts_sec=pts_sec,
                        captured_at_utc=now_dt,
                        width=int(raw_frame.width),
                        height=int(raw_frame.height),
                        _av_frame=raw_frame,
                    )
                    frame_index += 1

            # Flush delayed decoder frames on clean stream/file end.
            if not self._closed:
                for raw_frame in video_stream.decode(None):
                    if self._closed:
                        break
                    raw_pts = _extract_raw_pts(raw_frame, time_base)
                    pts_sec = pts_norm.next_pts(
                        raw_pts,
                        frame_index=frame_index,
                        fallback_step=fallback_step,
                    )
                    if self._is_file and self._pace_realtime:
                        if wall_origin is None:
                            wall_origin = monotonic()
                        else:
                            delay = (wall_origin + pts_sec) - monotonic()
                            if delay > 0.0:
                                self._sleep_paced(delay)
                                if self._closed or (
                                    self._pace_stop is not None and self._pace_stop.is_set()
                                ):
                                    break
                    now_dt = self._utc_now()
                    self.health.decoded_frames += 1
                    self.health.last_frame_at = now_dt
                    yield DecodedFrame(
                        source_session_id=session_id,
                        frame_index=frame_index,
                        pts_sec=pts_sec,
                        captured_at_utc=now_dt,
                        width=int(raw_frame.width),
                        height=int(raw_frame.height),
                        _av_frame=raw_frame,
                    )
                    frame_index += 1
                self.health.eof_reached = True
        except MediaSourceError as exc:
            self.health.state = "RECONNECTING"
            self.health.last_error = exc.reason
            raise
        except Exception as exc:
            if not self._closed:
                self.health.state = "RECONNECTING" if not self._is_file else "FAILED"
                self.health.last_error = self.health.last_error or _reason(exc)
                error = "SOURCE_DECODE_FAILED"
                if isinstance(exc, TimeoutError) or type(exc).__name__ == "ExitError":
                    error = "SOURCE_NO_PACKET"
                elif isinstance(exc, OSError):
                    error = "SOURCE_DISCONNECTED"
                raise MediaSourceError(
                    f"media decode error: {self.health.last_error}",
                    reason=error,
                    retry_standard=(
                        self._fast_rtsp
                        and not self.health.decoded_frames
                        and error == "SOURCE_DECODE_FAILED"
                    ),
                ) from None
        finally:
            self._close_container()

    def _close_container(self) -> None:
        try:
            self._resources.close()
        except Exception:
            pass

    def close(self) -> None:
        self._closed = True
        self.health.state = "STOPPED"
        self._close_container()
