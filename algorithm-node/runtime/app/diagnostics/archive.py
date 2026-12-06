"""Date and size rotation for the process's own structured log files."""

import logging
import re
import sys
from contextlib import suppress
from datetime import date, datetime, timedelta
from pathlib import Path
from time import monotonic
from typing import BinaryIO


def segments(directory: Path, service: str) -> list[tuple[int, Path]]:
    """Return owned segments in writing order. Segment names never shift during rotation."""
    pattern = re.compile(rf"{re.escape(service)}(?:\.([1-9][0-9]{{0,15}}))?\.log")
    result = []
    for path in directory.iterdir():
        match = pattern.fullmatch(path.name)
        if match and not path.is_symlink() and path.is_file():
            result.append((int(match[1] or 0), path))
    return sorted(result)


class DatedLogHandler(logging.Handler):
    def __init__(
        self, root: Path, service: str, max_bytes: int, backups: int, days: int, offset: str
    ) -> None:
        super().__init__()
        self.root = root.resolve()
        self.service = service
        self.max_bytes = max_bytes
        self.backups = backups
        self.days = days
        self.zone = datetime.strptime(offset, "%z").tzinfo
        self.day: date | None = None
        self.last_prune: date | None = None
        self.stream: BinaryIO | None = None
        self.last_error = float("-inf")
        self.index = 0

    def _discard_expired(self, today: date) -> None:
        cutoff = today - timedelta(days=self.days - 1)
        for directory in self.root.glob("[0-9][0-9][0-9][0-9]/[0-9][0-9]/[0-9][0-9]"):
            if directory.resolve() != directory or not directory.is_dir():
                continue
            try:
                stamp = date.fromisoformat("-".join(directory.relative_to(self.root).parts))
            except ValueError:
                continue
            if stamp >= cutoff:
                continue
            for _, file in segments(directory, self.service):
                with suppress(FileNotFoundError, PermissionError):
                    file.unlink()
            for folder in (directory, directory.parent, directory.parent.parent):
                with suppress(OSError):
                    folder.rmdir()

    def _open_segment(self, directory: Path, index: int) -> BinaryIO:
        suffix = f".{index}" if index else ""
        path = directory / f"{self.service}{suffix}.log"
        if path.resolve() != path:
            raise OSError("Unexpected log path")
        return path.open("ab")

    def _trim_segments(self, directory: Path) -> None:
        for _, file in segments(directory, self.service)[: -(self.backups + 1)]:
            with suppress(FileNotFoundError, PermissionError):
                file.unlink()

    def emit(self, record: logging.LogRecord) -> None:
        try:
            day = datetime.fromtimestamp(record.created, self.zone).date()
            directory = self.root.joinpath(*day.isoformat().split("-"))
            line = (self.format(record) + "\n").encode("utf-8", errors="backslashreplace")
            if self.stream is None or day != self.day:
                if self.stream is not None:
                    self.stream.close()
                    self.stream = None
                if directory.resolve() != directory:
                    raise OSError("Unexpected log directory")
                directory.mkdir(parents=True, exist_ok=True)
                existing = segments(directory, self.service)
                self.index = existing[-1][0] if existing else 0
                self.stream = self._open_segment(directory, self.index)
                self.day = day
                self._trim_segments(directory)
            if self.stream.tell() and self.stream.tell() + len(line) > self.max_bytes:
                self.stream.close()
                self.stream = None
                self.index += 1
                self.stream = self._open_segment(directory, self.index)
                self._trim_segments(directory)
            self.stream.write(line)
            self.stream.flush()
            if self.last_prune is None or day > self.last_prune:
                self.last_prune = day
                self._discard_expired(day)
        except (OSError, ValueError) as exc:
            if monotonic() - self.last_error >= 60:
                self.last_error = monotonic()
                print(f"Cannot maintain {self.service} log: {type(exc).__name__}", file=sys.stderr)

    def close(self) -> None:
        self.acquire()
        try:
            if self.stream is not None:
                self.stream.close()
                self.stream = None
            super().close()
        finally:
            self.release()
