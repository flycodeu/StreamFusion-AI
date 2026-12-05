import asyncio
import http.client
import logging
import sqlite3

from app.config.settings import Settings
from app.platform.task_sync.assignments import receive_assignment
from app.platform.task_sync.models import Inventory
from app.platform.transport.client import PlatformClient, RejectedRequest
from app.tasks.inbox.repository import TaskInbox

LOG = logging.getLogger("streamfusion.task_sync")


async def synchronize(settings: Settings) -> None:
    client = PlatformClient(settings)
    inbox = TaskInbox(settings.work_dir / "task-inbox.sqlite3")
    try:
        await _sync_loop(client, inbox)
    finally:
        # An in-flight to_thread request can outlive cancellation of its awaiter.
        await asyncio.to_thread(client.close)


async def _sync_loop(client: PlatformClient, inbox: TaskInbox) -> None:
    registered = False
    delay = 1
    while True:
        try:
            if not registered:
                await asyncio.to_thread(client.register)
                await asyncio.to_thread(inbox.initialize, client.instance)
                registered = True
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
            LOG.warning(
                "Task sync failed node=%s error=%s status=%s retrySeconds=%d",
                client.settings.node_id,
                type(exc).__name__,
                getattr(exc, "status", "-"),
                delay,
            )
            await asyncio.sleep(delay)
            delay = min(60, delay * 2)
