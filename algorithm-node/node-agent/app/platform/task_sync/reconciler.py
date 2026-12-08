"""Reconciles accepted platform assignments with local algorithm-runtime worker runs."""

from __future__ import annotations

import json
import logging
from collections.abc import Sequence
from dataclasses import dataclass
from datetime import UTC, datetime
from time import monotonic
from typing import Any

from app.core.enums import (
    ACTIVE_RUNTIME_STATES,
    AssignmentSyncState,
    DesiredState,
    ReasonCode,
    RunPhase,
    RunState,
)
from app.core.time_utils import parse_iso_utc, safe_pid, utc_now_iso
from app.platform.task_sync.models import Assignment
from app.platform.task_sync.run_actions import (
    WINDOW_REFRESH_MARGIN_SECONDS,
    handle_active_run,
    handle_failed_run,
    handle_stopped_run,
    handle_stopping_run,
    should_refresh_windows,
    start_new_run,
    stop_orphaned_and_retired,
)
from app.platform.transport.client import PlatformClient, RejectedRequest
from app.supervision.run_helpers import (
    log_runtime_error,
    safe_non_empty_str,
    safe_reason_code,
)
from app.supervision.runtime_client import RuntimeClient, RuntimeRejected, RuntimeUnavailable
from app.tasks.inbox.repository import TaskInbox
from app.tasks.runs.repository import RunRepository

LOG = logging.getLogger("streamfusion.task_sync.reconciler")

_WINDOW_MARGIN = WINDOW_REFRESH_MARGIN_SECONDS
_should_refresh_windows = should_refresh_windows
_utc_now = utc_now_iso
_safe_pid = safe_pid
_safe_str = safe_non_empty_str
_parse_iso_ts = parse_iso_utc


def _safe_reason(raw: object, fallback: str = ReasonCode.WORKER_CRASHED.value) -> str:
    return safe_reason_code(raw, fallback)


def _log_runtime_error(prefix: str, exc: RuntimeUnavailable, **ctx: object) -> None:
    log_runtime_error(LOG, prefix, exc, **ctx)


@dataclass(frozen=True)
class StopOutcome:
    stopped_run_ids: set[str]
    handled_keys: set[tuple[str, int]]


@dataclass(frozen=True)
class ReconcileOutcome:
    has_starting_workers: bool = False


def reconcile_stops(
    client: PlatformClient,
    inbox: TaskInbox,
    runs: RunRepository,
    runtime: RuntimeClient,
    inventory: Sequence[Assignment],
) -> StopOutcome:
    """Stop revoked/stopped workers on runtime BEFORE accepting new assignments."""
    stopped_run_ids: set[str] = set()
    handled_keys: set[tuple[str, int]] = set()
    for item in inventory:
        if item.desiredState != DesiredState.STOPPED:
            continue
        local = runs.get(item.assignmentId, item.taskVersion)
        target_run_id = item.runId or (local.run_id if local else None)
        if target_run_id is not None:
            try:
                runtime.stop_run(target_run_id)
                stopped_run_ids.add(target_run_id)
            except (RuntimeUnavailable, RuntimeRejected) as exc:
                _log_runtime_error(
                    "Failed to stop runtime worker before confirming STOPPED",
                    exc,
                    taskId=item.taskId,
                    runId=target_run_id,
                )
                continue
        if item.runId is not None or local is not None:
            try:
                client.report(item, RunState.STOPPED.value, run_id=item.runId)
            except RejectedRequest as exc:
                if exc.status not in (404, 409):
                    raise
            runs.delete(item.assignmentId, item.taskVersion)
            inbox.discard(item.assignmentId, item.taskVersion)
            handled_keys.add((item.assignmentId, item.taskVersion))
    return StopOutcome(stopped_run_ids=stopped_run_ids, handled_keys=handled_keys)


def reconcile_runs(
    client: PlatformClient,
    inbox: TaskInbox,
    runs: RunRepository,
    runtime: RuntimeClient,
    inventory: Sequence[Assignment],
    *,
    stopped_run_ids: set[str] | None = None,
    windows_expiry: dict[str, str | None] | None = None,
    accepted_leases: dict[tuple[str, int], str] | None = None,
) -> ReconcileOutcome:
    try:
        live_list = runtime.list_runs()
    except RuntimeUnavailable as exc:
        _log_runtime_error("Runtime unavailable during run reconciliation", exc)
        return ReconcileOutcome(has_starting_workers=False)

    already_stopped = set(stopped_run_ids) if stopped_run_ids else set()
    expiry_cache = windows_expiry if windows_expiry is not None else {}
    live_by_id: dict[str, dict[str, Any]] = {
        str(entry["runId"]): entry for entry in live_list if isinstance(entry.get("runId"), str)
    }
    inventory_keys: set[tuple[str, int]] = {
        (item.assignmentId, item.taskVersion) for item in inventory
    }

    # Protect active older versions of an assignment during in-place version upgrade until
    # the newer version reaches RUNNING and reports to Platform (make-before-break).
    upgrade_protected_by_item: dict[tuple[str, int], list[tuple[str, str, int]]] = {}
    upgrade_protected_run_ids: set[str] = set()
    upgrade_protected_keys: set[tuple[str, int]] = set()
    for item in inventory:
        if item.desiredState != DesiredState.RUNNING:
            continue
        for entry in live_list:
            live_run_id = entry.get("runId")
            live_aid = entry.get("assignmentId")
            live_ver = entry.get("taskVersion")
            live_state = entry.get("actualState")
            if (
                isinstance(live_run_id, str)
                and entry.get("agentInstanceId") == client.instance
                and live_aid == item.assignmentId
                and isinstance(live_ver, int)
                and live_ver < item.taskVersion
                and live_state in ACTIVE_RUNTIME_STATES
            ):
                triple = (live_run_id, str(live_aid), live_ver)
                upgrade_protected_by_item.setdefault(
                    (item.assignmentId, item.taskVersion), []
                ).append(triple)
                upgrade_protected_run_ids.add(live_run_id)
                upgrade_protected_keys.add((str(live_aid), live_ver))

    desired_active_run_ids: set[str] = set()
    has_starting_workers = False

    def _release_upgrade_protection(key: tuple[str, int]) -> None:
        for old_run_id, old_aid, old_ver in upgrade_protected_by_item.pop(key, ()):
            upgrade_protected_run_ids.discard(old_run_id)
            upgrade_protected_keys.discard((old_aid, old_ver))

    for item in inventory:
        if item.desiredState != DesiredState.RUNNING:
            continue
        if item.state not in {
            AssignmentSyncState.PENDING_SYNC,
            AssignmentSyncState.ACCEPTED,
            AssignmentSyncState.RUNNING,
        }:
            continue
        if inbox.digest(item.assignmentId, item.taskVersion) != item.sha256:
            continue

        local = runs.get(item.assignmentId, item.taskVersion)
        accepted_until = (accepted_leases or {}).get((item.assignmentId, item.taskVersion))
        if local is not None and local.epoch != item.assignmentEpoch:
            try:
                runtime.stop_run(local.run_id)
                already_stopped.add(local.run_id)
            except (RuntimeUnavailable, RuntimeRejected):
                pass
            runs.delete(item.assignmentId, item.taskVersion)
            local = None

        run_id = item.runId or (local.run_id if local else None)
        live = live_by_id.get(run_id) if run_id else None

        if live is not None:
            live_state = str(live.get("actualState") or RunState.PREPARING.value)
            live_phase = str(live.get("phase") or RunPhase.UNKNOWN.value)
            live_pid = safe_pid(live.get("pid"))

            if live_state == RunState.STOPPING:
                has_starting_workers = True
                handle_stopping_run(
                    item=item,
                    local=local,
                    live=live,
                    live_phase=live_phase,
                    live_pid=live_pid,
                    instance=client.instance,
                    runs=runs,
                )
                continue

            if live_state == RunState.STOPPED:
                if handle_stopped_run(
                    client=client, runs=runs, item=item, local=local, live=live
                ):
                    continue
                local = None
                run_id = None
                live = None

            if live is not None and live_state == RunState.FAILED:
                handle_failed_run(
                    client=client,
                    runs=runs,
                    item=item,
                    local=local,
                    live=live,
                    live_phase=live_phase,
                    live_pid=live_pid,
                )
                continue

            if live is not None and live_state in ACTIVE_RUNTIME_STATES:
                assert run_id is not None
                if handle_active_run(
                    client=client,
                    runs=runs,
                    runtime=runtime,
                    item=item,
                    local=local,
                    live=live,
                    run_id=run_id,
                    live_state=live_state,
                    live_phase=live_phase,
                    live_pid=live_pid,
                    accepted_until=accepted_until,
                    expiry_cache=expiry_cache,
                    already_stopped=already_stopped,
                    desired_active_run_ids=desired_active_run_ids,
                    release_upgrade_fn=_release_upgrade_protection,
                    clock_fn=monotonic,
                ):
                    has_starting_workers = True
                continue

        if local is not None and local.reported_terminal:
            continue

        raw_spec = inbox.get_spec(item.assignmentId, item.taskVersion)
        if raw_spec is None:
            continue
        try:
            spec_obj = json.loads(raw_spec.decode("utf-8"))
        except ValueError:
            continue
        if not isinstance(spec_obj, dict):
            continue

        started_lease_until = accepted_until
        if item.runId and local and local.run_id == item.runId:
            started_lease_until = local.lease_until
        deadline = parse_iso_utc(started_lease_until)
        if deadline is None or deadline <= datetime.now(UTC):
            continue
        try:
            valid_until, windows = client.fetch_windows(item)
        except RejectedRequest as exc:
            if exc.status in (404, 409):
                continue
            raise

        if start_new_run(
            client=client,
            runs=runs,
            runtime=runtime,
            item=item,
            local=local,
            run_id=run_id,
            spec_obj=spec_obj,
            windows=windows,
            valid_until=valid_until,
            started_lease_until=started_lease_until,
            expiry_cache=expiry_cache,
            already_stopped=already_stopped,
            desired_active_run_ids=desired_active_run_ids,
            release_upgrade_fn=_release_upgrade_protection,
            clock_fn=monotonic,
        ):
            has_starting_workers = True

    stop_orphaned_and_retired(
        live_list=live_list,
        instance=client.instance,
        runtime=runtime,
        runs=runs,
        inbox=inbox,
        inventory_keys=inventory_keys,
        desired_active_run_ids=desired_active_run_ids,
        already_stopped=already_stopped,
        upgrade_protected_run_ids=upgrade_protected_run_ids,
        upgrade_protected_keys=upgrade_protected_keys,
        expiry_cache=expiry_cache,
    )
    return ReconcileOutcome(has_starting_workers=has_starting_workers)
