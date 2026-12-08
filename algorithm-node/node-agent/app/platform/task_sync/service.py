import asyncio
import http.client
import logging
from datetime import datetime
from uuid import uuid4

from django.db import DatabaseError, transaction

from app.config.settings import Settings
from app.core.enums import TERMINAL_RUNTIME_STATES
from app.diagnostics.logging import trace_id
from app.event_records.harvester import harvest_runtime_events
from app.nodes import sources
from app.nodes.runtime import collect
from app.platform.reporting.sender import process_pending_reports
from app.platform.task_sync.exchange import sync_assignments
from app.platform.task_sync.status import update_sync_status
from app.platform.transport.client import PlatformClient, RejectedRequest
from app.supervision.runtime_client import RuntimeClient, RuntimeUnavailable
from app.tasks.db import db_session
from app.tasks.inbox.repository import TaskInbox
from app.tasks.runs.repository import RunRepository

LOG = logging.getLogger("streamfusion.task_sync")


async def _event_delivery_loop(
    client: PlatformClient,
    runtime_client: RuntimeClient,
    registered_ref: list[bool],
) -> None:
    """Deliver staged events and S3 evidence independently of assignment/lease renewal."""
    interval = max(1.0, min(5.0, float(client.settings.lease_renew_interval_seconds) / 2.0))
    while True:
        await asyncio.sleep(interval)
        if not registered_ref[0]:
            continue
        trace_token = trace_id.set(uuid4().hex)
        try:
            await asyncio.to_thread(_sync_events_step, client, runtime_client)
        except (
            OSError,
            http.client.HTTPException,
            RejectedRequest,
            DatabaseError,
            ValueError,
        ) as exc:
            LOG.warning(
                "Event delivery loop iteration failed node=%s error=%s",
                client.settings.node_id,
                type(exc).__name__,
            )
        finally:
            trace_id.reset(trace_token)


async def synchronize(settings: Settings) -> None:
    client = PlatformClient(settings)
    inbox = TaskInbox(sources.source_key(settings))
    runs = RunRepository()
    runtime = RuntimeClient(settings)
    registered_ref = [False]
    delivery_task = asyncio.create_task(
        _event_delivery_loop(client, runtime, registered_ref),
        name="platform-event-delivery",
    )
    try:
        await _sync_loop(
            client,
            inbox,
            runs,
            runtime,
            registered_ref=registered_ref,
            external_event_delivery=True,
        )
    finally:
        delivery_task.cancel()
        try:
            await delivery_task
        except asyncio.CancelledError:
            pass
        # Best-effort stop of workers owned by this agent instance on clean shutdown.
        if registered_ref[0]:
            await asyncio.to_thread(_stop_owned_runs, runtime, client.instance)
            await asyncio.to_thread(_notify_offline, client)
        # An in-flight to_thread request can outlive cancellation of its awaiter.
        await asyncio.to_thread(client.close)


def _fence_runtime(runtime: RuntimeClient, instance: str) -> None:
    try:
        runtime.fence(instance, scope="PLATFORM")
    except RuntimeUnavailable:
        pass


def _stop_owned_runs(runtime: RuntimeClient, instance: str) -> None:
    try:
        for run in runtime.list_runs():
            if (
                run.get("agentInstanceId") == instance
                and not str(run.get("assignmentId") or "").startswith("local-")
                and run.get("actualState") not in TERMINAL_RUNTIME_STATES
            ):
                runtime.stop_run(str(run["runId"]))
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
    registered_ref: list[bool] | None = None,
    external_event_delivery: bool = False,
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
    delay = 1
    while True:
        trace_token = trace_id.set(uuid4().hex)
        try:
            discovered, report = await asyncio.to_thread(collect, client.settings)
            if discovered != effective_scenarios:
                await asyncio.to_thread(client.register, discovered)
                effective_scenarios = discovered
                if registered_ref is not None:
                    registered_ref[0] = True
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
            )
            if not external_event_delivery:
                await asyncio.to_thread(_sync_events_step, client, runtime_client)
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
            DatabaseError,
            ValueError,
            KeyError,
            TypeError,
        ) as exc:
            if isinstance(exc, DatabaseError) and not registered:
                # Ownership can change while local initialization waits for MySQL.
                effective_scenarios = None
            if isinstance(exc, RejectedRequest) and exc.status in (401, 404, 409):
                if effective_scenarios is not None:
                    await asyncio.to_thread(_stop_owned_runs, runtime_client, client.instance)
                effective_scenarios = None
                registered = False
                if registered_ref is not None:
                    registered_ref[0] = False
                windows_expiry.clear()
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


def _sync_events_step(client: PlatformClient, runtime_client: RuntimeClient) -> None:
    harvest_runtime_events(client.settings, runtime_client)
    process_pending_reports(client)
