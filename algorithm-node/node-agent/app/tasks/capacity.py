"""One node's reservations: platform inbox, local starts and non-terminal Runtime runs."""

from __future__ import annotations

from collections.abc import Iterator
from contextlib import contextmanager
from threading import RLock
from typing import Any

from django.db import DatabaseError

from app.core.enums import TERMINAL_RUNTIME_STATES
from app.tasks.db import db_session
from app.tasks.inbox.repository import TaskInbox
from app.tasks.models import TaskRun

# One Agent owns the node. Only hold this lock while recording admission, never for HTTP.
admission_lock = RLock()
_local_starts: set[str] = set()


def occupied_assignments() -> set[str]:
    with admission_lock, db_session():
        active = TaskRun.objects.exclude(actual_state__in=TERMINAL_RUNTIME_STATES)
        return (
            TaskInbox().reserved_assignments()
            | set(active.values_list("assignment_id", flat=True))
            | _local_starts
        )


@contextmanager
def reserve_local(assignment: str, limit: int | None) -> Iterator[bool]:
    """Bridge the gap between the local admission decision and the persisted run record."""
    with admission_lock:
        admitted = limit is None or len(occupied_assignments() - {assignment}) < limit
        if admitted:
            _local_starts.add(assignment)
    try:
        yield admitted
    finally:
        if admitted:
            with admission_lock:
                _local_starts.discard(assignment)


def node_limit(agent: int | None, runtime: int | None) -> int | None:
    limits = [limit for limit in (agent, runtime) if limit is not None]
    return min(limits) if limits else None


def node_capacity(caps: dict[str, Any], agent_limit: int | None) -> dict[str, int | None]:
    maximum = caps.get("maxTasks")
    limit = node_limit(agent_limit, maximum)
    free = caps.get("availableSlots")
    used = max(caps.get("runningTasks") or 0, caps.get("occupied") or 0)
    if maximum is not None and free is not None:
        used = max(used, maximum - free)
    try:
        occupied = max(used, len(occupied_assignments()))
    except DatabaseError:
        return {"maxTasks": limit, "occupied": None, "availableSlots": None}
    if limit is not None:
        slots = max(0, limit - occupied)
        free = slots if free is None else min(free, slots)
    return {"maxTasks": limit, "occupied": occupied, "availableSlots": free}
