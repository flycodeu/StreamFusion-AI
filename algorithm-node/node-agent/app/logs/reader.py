import json
import re
from collections.abc import Iterator
from dataclasses import dataclass
from datetime import date, datetime
from pathlib import Path
from typing import BinaryIO

from app.diagnostics.archive import segments

PAGE_SIZE = 50
BLOCK_SIZE = 64 * 1024
MAX_LINE_BYTES = 256 * 1024


@dataclass(frozen=True)
class LogFile:
    path: Path
    size: int


def list_files(root: Path, service: str, day: str) -> list[LogFile]:
    root = root.resolve()
    if day == "legacy":
        directory = root
    else:
        parsed = date.fromisoformat(day)
        if parsed.isoformat() != day:
            raise ValueError("Invalid archive date")
        directory = root.joinpath(*day.split("-"))
    if not directory.is_dir() or directory.resolve() != directory:
        return []
    if day == "legacy":
        pattern = re.compile(rf"{re.escape(service)}\.log(?:\.([1-9][0-9]?))?")
        paths = sorted(
            (int(match[1] or 0), path)
            for path in directory.iterdir()
            if (match := pattern.fullmatch(path.name)) and not path.is_symlink() and path.is_file()
        )
    else:
        paths = list(reversed(segments(directory, service)))
    files = []
    for _, path in paths:
        try:
            files.append(LogFile(path, path.stat().st_size))
        except FileNotFoundError:
            continue  # The writer retired this segment during the directory listing.
    return files


def _lines_before(stream: BinaryIO, end: int) -> Iterator[tuple[int, bytes]]:
    suffix = b""
    while end:
        start = max(0, end - BLOCK_SIZE)
        stream.seek(start)
        block = stream.read(end - start)
        right = len(block)
        while (separator := block.rfind(b"\n", 0, right)) >= 0:
            line = block[separator + 1 : right] + suffix
            if line:
                yield start + separator + 1, line
            suffix = b""
            right = separator
        suffix = (block[:right] + suffix)[:MAX_LINE_BYTES]
        end = start
    if suffix:
        yield 0, suffix


def _format_timestamp(raw: str) -> str:
    if not raw:
        return ""
    try:
        return datetime.fromisoformat(raw).strftime("%Y-%m-%d %H:%M:%S")
    except ValueError:
        return raw


def read_page(
    file: LogFile, before: int | None, level: str, search: str
) -> tuple[list[dict[str, str]], int | None]:
    rows: list[dict[str, str]] = []
    cursor: int | None = None
    term = search.casefold()
    with file.path.open("rb") as stream:
        for position, line in _lines_before(
            stream, min(file.size, before) if before is not None else file.size
        ):
            raw = line.decode("utf-8", errors="replace").strip()
            if not raw:
                continue
            try:
                payload = json.loads(raw)
            except (ValueError, RecursionError):
                payload = None
            if not isinstance(payload, dict):
                payload = {"message": raw}
            row = {
                key: str(payload.get(key) or "")
                for key in (
                    "timestamp",
                    "level",
                    "message",
                    "traceId",
                    "exception",
                    "taskId",
                    "runId",
                    "eventId",
                )
            }
            row["timestamp"] = _format_timestamp(row["timestamp"])
            if level and row["level"] != level:
                continue
            if term and not any(term in v.casefold() for v in row.values()):
                continue
            if len(rows) == PAGE_SIZE:
                return rows, cursor
            rows.append(row)
            cursor = position
    return rows, None
