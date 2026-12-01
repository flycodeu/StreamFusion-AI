"""Parse FFmpeg's diagnostics and segment index for the session."""

from __future__ import annotations

import csv
import math
import re
from dataclasses import dataclass
from pathlib import Path

_FRAME = re.compile(
    rb"\[showinfo@(decoded|sample) @ [^]]+\].*?\bn:\s*(\d+)\s+pts:\s*\S+\s+pts_time:(\S+)"
)
_DECODE_ERROR = re.compile(
    rb"error while decoding|corrupt decoded frame|invalid nal|decode_slice_header", re.I
)
_SEGMENT = re.compile(r"segment-[0-9]{6}\.mkv")


@dataclass(frozen=True, slots=True)
class FrameMetadata:
    sample_index: int | None
    pts_seconds: float | None


def parse_frame(line: bytes) -> FrameMetadata | None:
    match = _FRAME.search(line)
    if match is None:
        return None
    try:
        value = float(match[3])
        pts = value if math.isfinite(value) else None
    except ValueError:
        pts = None
    sample_index = int(match[2]) if match[1] == b"sample" else None
    return FrameMetadata(sample_index, pts)


def is_decode_error(line: bytes) -> bool:
    return _DECODE_ERROR.search(line) is not None


def read_segment_index(output_dir: Path, max_files: int) -> list[tuple[Path, float, float]]:
    index = output_dir / "segment-index.csv"
    if not index.exists() or index.stat().st_size > 256 * 1024:
        return []
    segments: list[tuple[Path, float, float]] = []
    with index.open(newline="", encoding="utf-8") as stream:
        for row in csv.reader(stream):
            if len(segments) >= max_files or len(row) != 3:
                break
            if not _SEGMENT.fullmatch(row[0]):
                continue
            try:
                start, end = float(row[1]), float(row[2])
            except ValueError:
                continue
            path = output_dir / row[0]
            if math.isfinite(start) and math.isfinite(end) and end >= start and path.is_file():
                segments.append((path, start, end))
    return segments
