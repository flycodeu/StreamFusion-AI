import asyncio
import logging
import os
from contextlib import suppress
from typing import cast

from asgiref.typing import ASGI3Application, ASGIReceiveCallable, ASGISendCallable, Scope
from django.conf import settings
from django.core.asgi import get_asgi_application

os.environ.setdefault("DJANGO_SETTINGS_MODULE", "app.console.settings")
web = cast(ASGI3Application, get_asgi_application())

from app.diagnostics.logging import configure_logging, restore_logging  # noqa: E402
from app.event_records.harvester import collect_runtime_events  # noqa: E402
from app.platform.task_sync.service import synchronize  # noqa: E402
from app.resources.instance import sampler  # noqa: E402
from app.supervision.instance import AgentAlreadyRunning, claim_work_directory  # noqa: E402
from app.tasks.local.supervisor import supervise_local  # noqa: E402


async def application(scope: Scope, receive: ASGIReceiveCallable, send: ASGISendCallable) -> None:
    if scope["type"] != "lifespan":
        if scope["type"] == "http" and not scope.get("state", {}).get("node_agent_ready"):
            await send(
                {"type": "http.response.start", "status": 503, "headers": [], "trailers": False}
            )
            await send(
                {
                    "type": "http.response.body",
                    "body": b"Node Agent requires ASGI lifespan.",
                    "more_body": False,
                }
            )
            return
        await web(scope, receive, send)
        return
    if (await receive())["type"] != "lifespan.startup":
        return
    node = settings.NODE
    try:
        claim_work_directory(node.work_dir)
    except (AgentAlreadyRunning, OSError) as exc:
        await send({"type": "lifespan.startup.failed", "message": str(exc)})
        return
    previous = configure_logging(
        "node-agent",
        node.work_dir,
        node.log_level,
        node.log_max_bytes,
        node.log_backups,
        node.log_timezone,
        node.log_retention_days,
    )
    sampler.start()
    open_ready = asyncio.Event()
    collector = asyncio.create_task(collect_runtime_events(node, open_ready.set))
    local_sync = asyncio.create_task(supervise_local(node))
    sync = asyncio.create_task(synchronize(node, open_ready)) if node.platform_url else None
    cancelled = False
    try:
        logging.getLogger("streamfusion.lifecycle").info(
            "Django node started environment=%s port=%s", node.environment, node.port
        )
        scope.setdefault("state", {})["node_agent_ready"] = True
        await send({"type": "lifespan.startup.complete"})
        try:
            await receive()
        except asyncio.CancelledError:
            cancelled = True
    finally:
        sampler.stop()
        for bg in (collector, local_sync, sync):
            if bg is not None:
                bg.cancel()
                with suppress(asyncio.CancelledError):
                    await bg
        logging.getLogger("streamfusion.lifecycle").info("Django node stopping")
        restore_logging(previous)
    if not cancelled:
        await send({"type": "lifespan.shutdown.complete"})
