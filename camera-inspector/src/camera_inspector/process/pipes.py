"""Pipes that can defer close until an in-flight operation returns."""

from __future__ import annotations

import io
import threading
from collections.abc import Buffer


class ProcessPipe(io.FileIO):
    """Defer native close until an in-flight read/write returns, without waiting here."""

    def __init__(self, descriptor: int, mode: str) -> None:
        self._operation_lock = threading.Lock()
        self._active_operations = 0
        self._close_requested = False
        super().__init__(descriptor, mode, closefd=True)

    def _begin(self) -> None:
        with self._operation_lock:
            if self._close_requested:
                raise ValueError("operation on closing process pipe")
            self._active_operations += 1

    def _finish(self) -> None:
        with self._operation_lock:
            self._active_operations -= 1
            if self._close_requested and self._active_operations == 0:
                super().close()

    def read(self, size: int | None = -1) -> bytes:
        self._begin()
        try:
            data = super().read(size)
            if data is None:
                raise BlockingIOError("process pipe is not configured for nonblocking reads")
            return data
        finally:
            self._finish()

    def write(self, data: Buffer) -> int:
        self._begin()
        try:
            written = super().write(data)
            if written is None:
                raise BlockingIOError("process pipe is not configured for nonblocking writes")
            return written
        finally:
            self._finish()

    def close(self) -> None:
        with self._operation_lock:
            self._close_requested = True
            if self._active_operations == 0:
                super().close()
