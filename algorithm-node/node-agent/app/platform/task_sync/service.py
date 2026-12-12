import asyncio
import http.client
import logging
from datetime import datetime
from functools import partial
from uuid import uuid4

from django.db import DatabaseError, transaction

from app.config.settings import Settings
from app.core.enums import TERMINAL_RUNTIME_STATES
from app.diagnostics.logging import trace_id
from app.event_records.polling import poll_events
from app.nodes import sources
from app.nodes.runtime import collect
from app.platform.reporting.sender import process_pending_reports
from app.platform.reporting.video import process_pending_videos
from app.platform.task_sync.exchange import sync_assignments
from app.platform.task_sync.reconciler import StartCursor
from app.platform.task_sync.source_health import monitor_sources
from app.platform.task_sync.status import update_sync_status
from app.platform.transport.client import PlatformClient, RejectedRequest
from app.supervision.runtime_client import RuntimeClient, RuntimeUnavailable
from app.tasks.db import db_session
from app.tasks.inbox.repository import TaskInbox
from app.tasks.runs.repository import RunRepository

LOG = logging.getLogger("streamfusion.task_sync")


async def synchronize(settings: Settings, open_ready: asyncio.Event | None = None) -> None:
    client = PlatformClient(settings)
    inbox = TaskInbox(sources.source_key(settings))
    runs = RunRepository()
    runtime = RuntimeClient(settings)
    registered = asyncio.Event()
    evidence_ready = asyncio.Event()
    delivery_tasks = [
        asyncio.create_task(
            monitor_sources(client, runtime, registered), name="platform-source-health"
        ),
        asyncio.create_task(
            poll_events(
                settings.node_id,
                partial(process_pending_reports, client, revision=1),
                registered=registered,
                wake=open_ready,
                on_progress=evidence_ready.set,
            ),
            name="platform-event-delivery",
        ),
        asyncio.create_task(
            poll_events(
                settings.node_id,
                partial(process_pending_reports, client, revision=2),
                registered=registered,
                wake=evidence_ready,
            ),
            name="platform-evidence-delivery",
        ),
        asyncio.create_task(
            poll_events(
                settings.node_id, partial(process_pending_videos, client), registered=registered
            ),
            name="platform-video-delivery",
        ),
    ]
    try:
        await _sync_loop(client, inbox, runs, runtime, registration=registered)
    finally:
        for task in delivery_tasks:
            task.cancel()
        await asyncio.gather(*delivery_tasks, return_exceptions=True)
        # Best-effort stop of workers owned by this agent instance on clean shutdown.
        if registered.is_set():
            await asyncio.to_thread(_stop_owned_runs, runtime, client.instance, handover=True)
            await asyncio.to_thread(_notify_offline, client)
        # An in-flight to_thread request can outlive cancellation of its awaiter.
        await asyncio.to_thread(client.close)


def _fence_runtime(runtime: RuntimeClient, instance: str) -> None:
    runtime.fence(instance, scope="PLATFORM")


def _stop_owned_runs(runtime: RuntimeClient, instance: str, *, handover: bool = False) -> None:
    try:
        for run in runtime.list_runs():
            if (
                run.get("agentInstanceId") == instance
                and not str(run.get("assignmentId") or "").startswith("local-")
                and run.get("actualState") not in TERMINAL_RUNTIME_STATES
            ):
                run_id = str(run["runId"])
                if handover:
                    runtime.stop_run(run_id, handover=True)
                else:
                    runtime.stop_run(run_id)
    except RuntimeUnavailable:
        pass


def _prepare_local(client: PlatformClient, inbox: TaskInbox, runs: RunRepository) -> None:
    with db_session(), transaction.atomic():
        sources.connected(client.settings)
        inbox.initialize(client.instance)
        runs.initialize(client.instance)


def _notify_offline(client: PlatformClient) -> None:
    try:
        client.offline()
    except (OSError, http.client.HTTPException, RejectedRequest):
        pass


async def _sync_loop(
    client: PlatformClient,
    inbox: TaskInbox,
    runs: RunRepository | None = None,
    runtime: RuntimeClient | None = None,
    *,
    registration: asyncio.Event | None = None,
) -> None:
    tz = datetime.strptime(client.settings.log_timezone, "%z").tzinfo
    run_store = runs if runs is not None else RunRepository()
    runtime_client = runtime if runtime is not None else RuntimeClient(client.settings)
    registered = False
    effective_scenarios: dict[str, str] | None = None
    update_sync_status(
        registered=False,
        instanceId="",
        revision=None,
        lastSyncAt=None,
        lastError=None,
        retrySeconds=None,
        reportError=None,
    )
    windows_expiry: dict[str, str | None] = {}
    start_cursor = StartCursor()
    delay = 1
    while True:
        trace_token = trace_id.set(uuid4().hex)
        try:
            discovered, report = await asyncio.to_thread(collect, client.settings)
            if discovered != effective_scenarios:
                await asyncio.to_thread(client.register, discovered)
                effective_scenarios = discovered
                if registration is not None:
                    registration.set()
                update_sync_status(instanceId=client.instance)
            if not registered:
                await asyncio.to_thread(_prepare_local, client, inbox, run_store)
                await asyncio.to_thread(_fence_runtime, runtime_client, client.instance)
                registered = True
                update_sync_status(registered=True)

            await asyncio.to_thread(_publish_capability, client, report)
            revision, starting = await asyncio.to_thread(
                sync_assignments,
                client,
                inbox,
                run_store,
                runtime_client,
                discovered,
                windows_expiry,
                start_cursor,
            )
            await asyncio.to_thread(sources.synced, client.settings)
            update_sync_status(
                revision=revision,
                lastSyncAt=datetime.now(tz).strftime("%Y-%m-%d %H:%M:%S"),
                lastError=None,
                retrySeconds=None,
            )
            watch_seconds = (
                1 if starting else max(1, min(8, client.settings.lease_renew_interval_seconds // 2))
            )
            await asyncio.to_thread(client.watch, revision, watch_seconds)
            delay = 1
        except (
            OSError,
            http.client.HTTPException,
            RejectedRequest,
            RuntimeUnavailable,
            DatabaseError,
            ValueError,
            KeyError,
            TypeError,
        ) as exc:
            if isinstance(exc, DatabaseError) and not registered:
                # Ownership can change while local initialization waits for MySQL.
                effective_scenarios = None
            if isinstance(exc, RejectedRequest) and exc.status in (401, 403, 404, 409):
                if effective_scenarios is not None:
                    await asyncio.to_thread(_stop_owned_runs, runtime_client, client.instance)
                effective_scenarios = None
                registered = False
                if registration is not None:
                    registration.clear()
                windows_expiry.clear()
                start_cursor = StartCursor()
            status = getattr(exc, "status", "-")
            path = getattr(exc, "path", "-") or "-"
            code = getattr(exc, "code", "-") or "-"
            is_register_conflict = (
                isinstance(exc, RejectedRequest)
                and exc.status == 409
                and exc.path == "/nodes/register"
            )
            retry_delay = min(15, delay) if is_register_conflict else delay
            last_error = (
                "节点实例冲突：旧实例租约未释放或存在同 nodeId 并发进程 (status=409)"
                if is_register_conflict
                else (
                    f"{type(exc).__name__} {path} (status={status})"
                    if path != "-"
                    else f"{type(exc).__name__} (status={status})"
                )
            )
            update_sync_status(
                registered=registered,
                lastError=last_error,
                retrySeconds=retry_delay,
            )
            LOG.warning(
                "Task sync failed node=%s path=%s error=%s status=%s code=%s retrySeconds=%d",
                client.settings.node_id,
                path,
                type(exc).__name__,
                status,
                code,
                retry_delay,
            )
            await asyncio.sleep(retry_delay)
            next_cap = 15 if is_register_conflict else 60
            delay = min(next_cap, delay * 2)
        finally:
            trace_id.reset(trace_token)


def _publish_capability(client: PlatformClient, report: dict[str, object]) -> None:
    try:
        client.request("/nodes/capabilities", report)
    except RejectedRequest as exc:
        if exc.status in (401, 409):
            raise
        message = f"能力上报被拒 (HTTP {exc.status})"
        update_sync_status(reportError=message)
        LOG.warning(
            "Capability telemetry rejected node=%s status=%d", client.settings.node_id, exc.status
        )
    except (OSError, http.client.HTTPException) as exc:
        update_sync_status(reportError="能力报告未获确认，请检查平台连接")
        LOG.warning(
            "Capability report not acknowledged node=%s error=%s",
            client.settings.node_id,
            type(exc).__name__,
        )
    else:
        update_sync_status(reportError=None)
