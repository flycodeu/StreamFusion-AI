"""Thread-safe Django database connection lifecycle helpers."""

from __future__ import annotations

from collections.abc import Iterator
from contextlib import contextmanager

from django.db import close_old_connections, connection


@contextmanager
def db_session() -> Iterator[None]:
    """Ensure stale MySQL connections are refreshed around worker-thread ORM operations."""
    if connection.in_atomic_block:
        yield
        return
    close_old_connections()
    try:
        yield
    finally:
        close_old_connections()
