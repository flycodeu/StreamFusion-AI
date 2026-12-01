"""FFmpeg command construction for inspection media sessions."""

from __future__ import annotations

import shutil
from pathlib import Path

from camera_inspector.errors import InspectionError
from camera_inspector.media.model import MediaSpec


def media_executable(value: str) -> str:
    located = shutil.which(value)
    if located is None:
        raise InspectionError("FFMPEG_UNAVAILABLE", 503)
    return str(Path(located).resolve())


def ffmpeg_command(spec: MediaSpec) -> list[str]:
    source = spec.source.get_secret_value()
    args = [
        media_executable(spec.ffmpeg_path),
        "-hide_banner",
        "-nostats",
        "-loglevel",
        "info",
        "-copyts",
        "-start_at_zero",
        "-filter_threads",
        "1",
    ]
    if Path(source).is_absolute():
        args += ["-protocol_whitelist", "file"]
        if spec.read_file_realtime:
            args += ["-re"]
    elif source.lower().startswith("rtsp:"):
        args += [
            "-protocol_whitelist",
            "rtsp,tcp,udp,rtp",
            "-rtsp_transport",
            "tcp",
            "-timeout",
            str(int(spec.startup_timeout_seconds * 1_000_000)),
        ]
    else:
        args += [
            "-protocol_whitelist",
            "http,https,tcp,tls,crypto",
            "-rw_timeout",
            str(int(spec.startup_timeout_seconds * 1_000_000)),
        ]
    filters = (
        "showinfo@decoded=checksum=0,"
        f"select='isnan(prev_selected_t)+gte(t-prev_selected_t,{1 / spec.sample_fps:.9f})',"
        f"scale={spec.width}:{spec.height},format=rgb24,showinfo@sample=checksum=0"
    )
    args += [
        "-threads",
        "1",
        "-i",
        source,
        "-map",
        "0:v:0",
        "-an",
        "-sn",
        "-dn",
        "-vf",
        filters,
        "-c:v",
        "rawvideo",
        "-threads",
        "1",
        "-fps_mode",
        "passthrough",
        "-f",
        "rawvideo",
        "pipe:1",
    ]
    if spec.record_original:
        args += [
            "-map",
            "0:v:0",
            "-an",
            "-sn",
            "-dn",
            "-c:v",
            "copy",
            "-f",
            "segment",
            "-segment_format",
            "matroska",
            "-segment_time",
            str(spec.segment_seconds),
            "-segment_list",
            "segment-index.csv",
            "-segment_list_type",
            "csv",
            "-segment_list_size",
            str(spec.max_cache_files),
            "-reset_timestamps",
            "1",
            "segment-%06d.mkv",
        ]
    return args
