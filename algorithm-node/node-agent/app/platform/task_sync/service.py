import asyncio
import http.client
import logging
import sqlite3
from datetime import datetime
from threading import Lock
from typing import Any

from app.config.settings import Settings
from app.platform.task_sync.assignments import receive_assignment
from app.platform.task_sync.models import Inventory
from app.platform.transport.client import PlatformClient, RejectedRequest
from app.tasks.inbox.repository import TaskInbox

LOG = logging.getLogger("streamfusion.task_sync")

_sync_lock = Lock()
_sync_state: dict[str, Any] = {
    "registered": False,
    "instanceId": "",
    "revision": None,
    "lastSyncAt": None,
    "lastError": None,
    "retrySeconds": None,
}


def get_sync_status() -> dict[str, Any]:
    with _sync_lock:
        return dict(_sync_state)


def _update_sync_status(**updates: Any) -> None:
    with _sync_lock:
        _sync_state.update(updates)


async def synchronize(settings: Settings) -> None:
    client = PlatformClient(settings)
    inbox = TaskInbox(settings.work_dir / "task-inbox.sqlite3")
    try:
        await _sync_loop(client, inbox)
    finally:
        # An in-flight to_thread request can outlive cancellation of its awaiter.
        await asyncio.to_thread(client.close)


async def _sync_loop(client: PlatformClient, inbox: TaskInbox) -> None:
    tz = datetime.strptime(client.settings.log_timezone, "%z").tzinfo
    registered = False
    delay = 1
    while True:
        try:
            if not registered:
                await asyncio.to_thread(client.register)
                await asyncio.to_thread(inbox.initialize, client.instance)
                registered = True
                _update_sync_status(
                    registered=True,
                    instanceId=client.instance,
                    lastError=None,
                    retrySeconds=None,
                )
            after, version = 0, 0
            while True:
                data = await asyncio.to_thread(
                    client.request,
                    "/nodes/sync",
                    {
                        "instanceId": client.instance,
                        "afterId": after,
                        "afterVersion": version,
                    },
                )
                page = Inventory.model_validate_json(data)
                if page.hasMore:
                    if not page.assignments:
                        raise ValueError("empty continuation page")
                    last = page.assignments[-1]
                    cursor = int(last.assignmentId), last.taskVersion
                    if cursor <= (after, version):
                        raise ValueError("inventory cursor did not advance")
                    after, version = cursor
                for item in page.assignments:
                    try:
                        await asyncio.to_thread(receive_assignment, client, inbox, item)
                    except RejectedRequest as exc:
                        if exc.status not in (404, 409):
                            raise
                if not page.hasMore:
                    break
            _update_sync_status(
                revision=page.assignmentRevision,
                lastSyncAt=datetime.now(tz).strftime("%Y-%m-%d %H:%M:%S"),
                lastError=None,
                retrySeconds=None,
            )
            await asyncio.to_thread(
                client.request, f"/nodes/watch?sinceRevision={page.assignmentRevision}&seconds=8"
            )
            delay = 1
        except (
            OSError,
            http.client.HTTPException,
            RejectedRequest,
            sqlite3.Error,
            ValueError,
            KeyError,
            TypeError,
        ) as exc:
            if isinstance(exc, RejectedRequest) and exc.status in (401, 404, 409):
                registered = False
            status = getattr(exc, "status", "-")
            _update_sync_status(
                registered=registered,
                lastError=f"{type(exc).__name__} (status={status})",
                retrySeconds=delay,
            )
            LOG.warning(
                "Task sync failed node=%s error=%s status=%s retrySeconds=%d",
                client.settings.node_id,
                type(exc).__name__,
                status,
                delay,
            )
            await asyncio.sleep(delay)
            delay = min(60, delay * 2)
