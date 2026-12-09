"""Schedule bounded event work independently of inference and lease renewal."""

import asyncio
import http.client
import logging
from collections.abc import Callable
from uuid import uuid4

from django.db import DatabaseError

from app.diagnostics.logging import trace_id
from app.platform.transport.client import RejectedRequest

LOG = logging.getLogger("streamfusion.event_polling")
ACTIVE_INTERVAL = 0.1
MAX_IDLE_INTERVAL = 1.0


async def poll_events(
    node_id: str,
    step: Callable[[], int],
    *,
    registered: asyncio.Event | None = None,
    wake: asyncio.Event | None = None,
    on_progress: Callable[[], None] | None = None,
) -> None:
    interval = ACTIVE_INTERVAL
    while True:
        if registered is not None:
            await registered.wait()
        if wake is not None:
            # Signals received while the worker is running must survive this iteration.
            wake.clear()
        token = trace_id.set(uuid4().hex)
        try:
            progress = await asyncio.to_thread(step)
        except (
            OSError,
            http.client.HTTPException,
            RejectedRequest,
            DatabaseError,
            ValueError,
        ) as exc:
            LOG.warning("Event work failed node=%s error=%s", node_id, type(exc).__name__)
            progress = 0
        finally:
            trace_id.reset(token)
        if progress:
            interval = ACTIVE_INTERVAL
            if on_progress is not None:
                on_progress()
        if wake is None:
            await asyncio.sleep(interval)
        else:
            try:
                await asyncio.wait_for(wake.wait(), interval)
            except TimeoutError:
                pass
        if not progress:
            interval = min(interval * 2, MAX_IDLE_INTERVAL)
