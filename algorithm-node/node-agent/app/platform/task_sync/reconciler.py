"""Reconciles accepted platform assignments with local algorithm-runtime worker runs."""

from __future__ import annotations

import http.client
import json
import logging
from collections.abc import Iterator, Sequence
from contextlib import contextmanager
from dataclasses import dataclass, field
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
from app.core.time_utils import parse_iso_utc, safe_pid
from app.platform.task_sync.assignments import receive_assignment
from app.platform.task_sync.models import Assignment
from app.platform.task_sync.run_actions import (
    handle_active_run,
    handle_failed_run,
    handle_stopped_run,
    handle_stopping_run,
    refresh_windows,
    report_start_failure,
    start_new_run,
    stop_orphaned_and_retired,
)
from app.platform.transport.client import PlatformClient, RejectedRequest, ResponseTooLarge
from app.supervision.run_helpers import log_runtime_error
from app.supervision.runtime_client import RuntimeClient, RuntimeRejected, RuntimeUnavailable
from app.tasks.inbox.repository import TaskInbox
from app.tasks.runs.repository import RunRecord, RunRepository

LOG = logging.getLogger("streamfusion.task_sync.reconciler")

type _PendingStart = tuple[Assignment, RunRecord | None, str | None]


@dataclass
class StartCursor:
    """Resume at the first deferred assignment if stream lookup exhausts a sync round."""

    next_key: tuple[str, int] | None = None

    def take(self, pending: list[_PendingStart], budget: float) -> Iterator[_PendingStart]:
        offset = 0
        if self.next_key is not None:
            for index, (item, _, _) in enumerate(pending):
                if (item.assignmentId, item.taskVersion) == self.next_key:
                    offset = index
                    break
        self.next_key = None
        deadline = monotonic() + budget
        for index in range(len(pending)):
            row = pending[(offset + index) % len(pending)]
            if index and monotonic() >= deadline:
                item = row[0]
                self.next_key = (item.assignmentId, item.taskVersion)
                break
            yield row


@contextmanager
def _assignment_io(item: Assignment, operation: str) -> Iterator[None]:
    """Retry a single assignment next sync. Node authentication failures must escape."""
    try:
        yield
    except (
        RejectedRequest,
        OSError,
        http.client.HTTPException,
        json.JSONDecodeError,
        UnicodeDecodeError,
        ResponseTooLarge,
    ) as exc:
        if isinstance(exc, RejectedRequest) and exc.status in (401, 403):
            raise
        LOG.warning(
            "Assignment %s interrupted taskId=%s assignmentId=%s version=%d runId=%s"
            " error=%s status=%s",
            operation,
            item.taskId,
            item.assignmentId,
            item.taskVersion,
            item.runId or "-",
            type(exc).__name__,
            getattr(exc, "status", "-"),
        )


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
                log_runtime_error(
                    LOG,
                    "Failed to stop runtime worker before confirming STOPPED",
                    exc,
                    taskId=item.taskId,
                    runId=target_run_id,
                )
                continue
        with _assignment_io(item, "stop"):
            if target_run_id is None:
                receive_assignment(client, inbox, item, runs=runs)
                continue
            try:
                client.report(item, RunState.STOPPED.value, run_id=item.runId)
            except RejectedRequest as exc:
                if exc.status not in (404, 409):
                    raise
            runs.delete(item.assignmentId, item.taskVersion)
            inbox.discard(item.assignmentId, item.taskVersion)
            handled_keys.add((item.assignmentId, item.taskVersion))
    return StopOutcome(stopped_run_ids=stopped_run_ids, handled_keys=handled_keys)


def _pending_upgrades(
    inventory: Sequence[Assignment],
    confirmed: set[tuple[str, int]],
    live_list: list[dict[str, Any]],
    instance: str,
) -> tuple[set[str], set[tuple[str, int]]]:
    """Keep older workers until a newer version has a confirmed RUNNING receipt."""
    requested: dict[str, int] = {}
    applied: dict[str, int] = {}
    for item in inventory:
        if item.desiredState == DesiredState.RUNNING:
            aid = item.assignmentId
            requested[aid] = max(requested.get(aid, 0), item.taskVersion)
    for aid, version in confirmed:
        applied[aid] = max(applied.get(aid, 0), version)

    run_ids: set[str] = set()
    keys: set[tuple[str, int]] = set()
    for live in live_list:
        run_id = live.get("runId")
        assignment = live.get("assignmentId")
        active_version = live.get("taskVersion")
        if (
            live.get("agentInstanceId") == instance
            and live.get("actualState") in ACTIVE_RUNTIME_STATES
            and isinstance(run_id, str)
            and isinstance(assignment, str)
            and isinstance(active_version, int)
            and applied.get(assignment, 0) <= active_version < requested.get(assignment, 0)
        ):
            run_ids.add(run_id)
            keys.add((assignment, active_version))
    return run_ids, keys


@dataclass
class _RunRound:
    """Local state shared by renewals, first starts and cleanup in one inventory round."""

    client: PlatformClient
    inbox: TaskInbox
    runs: RunRepository
    runtime: RuntimeClient
    stopped: set[str]
    expiry: dict[str, str | None]
    scenarios: dict[str, str] | None
    accepted_leases: dict[tuple[str, int], str] | None
    active: set[str] = field(default_factory=set)
    confirmed: set[tuple[str, int]] = field(default_factory=set)
    starts: list[_PendingStart] = field(default_factory=list)
    windows: list[tuple[Assignment, str]] = field(default_factory=list)
    starting: bool = False

    def grant(self, item: Assignment) -> str | None:
        if self.scenarios is None:
            return (self.accepted_leases or {}).get((item.assignmentId, item.taskVersion))
        return receive_assignment(
            self.client, self.inbox, item, scenarios=self.scenarios, runs=self.runs
        )

    def reconcile(self, inventory: Sequence[Assignment], live_list: list[dict[str, Any]]) -> None:
        live_by_id = {
            entry["runId"]: entry for entry in live_list if isinstance(entry.get("runId"), str)
        }
        records = self.runs.list_by_key()
        workers: list[tuple[Assignment, RunRecord | None, dict[str, Any]]] = []
        for item in inventory:
            if item.desiredState != DesiredState.RUNNING or item.state not in {
                AssignmentSyncState.PENDING_SYNC,
                AssignmentSyncState.ACCEPTED,
                AssignmentSyncState.RUNNING,
            }:
                continue
            local = records.get((item.assignmentId, item.taskVersion))
            if local is not None and local.epoch != item.assignmentEpoch:
                try:
                    self.runtime.stop_run(local.run_id)
                    self.stopped.add(local.run_id)
                except RuntimeUnavailable as exc:
                    log_runtime_error(LOG, "Failed to stop outdated run", exc, runId=local.run_id)
                    continue
                self.runs.delete(item.assignmentId, item.taskVersion)
                local = None
            run_id = item.runId or (local.run_id if local else None)
            live = live_by_id.get(run_id) if run_id else None
            if live is not None:
                if self.inbox.digest(item.assignmentId, item.taskVersion) == item.sha256:
                    workers.append((item, local, live))
            elif local is None or not local.reported_terminal:
                self.starts.append((item, local, run_id))

        # Keep the catalog order for starts. For active workers the shortest lease goes first.
        workers.sort(key=lambda row: _lease_priority(row[1], row[2]))
        for item, local, live in workers:
            with _assignment_io(item, "worker"):
                self.update_worker(item, local, live)
        for item, active_id in self.windows:
            with _assignment_io(item, "windows"):
                refresh_windows(self.client, self.runtime, item, active_id, self.expiry)

    def update_worker(
        self, item: Assignment, local: RunRecord | None, live: dict[str, Any]
    ) -> None:
        state = str(live.get("actualState") or RunState.PREPARING.value)
        phase = str(live.get("phase") or RunPhase.UNKNOWN.value)
        pid = safe_pid(live.get("pid"))
        if state == RunState.STOPPING:
            self.starting = True
            handle_stopping_run(
                item=item,
                local=local,
                live=live,
                live_phase=phase,
                live_pid=pid,
                instance=self.client.instance,
                runs=self.runs,
            )
        elif state == RunState.STOPPED:
            if not handle_stopped_run(
                client=self.client, runs=self.runs, item=item, local=local, live=live
            ):
                self.starts.append((item, None, None))
        elif state == RunState.FAILED:
            handle_failed_run(
                client=self.client,
                runs=self.runs,
                item=item,
                local=local,
                live=live,
                live_phase=phase,
                live_pid=pid,
            )
        elif state in ACTIVE_RUNTIME_STATES:
            run_id = str(live["runId"])
            # A failed receipt must not let orphan cleanup kill a matching worker.
            self.active.add(run_id)
            starting = handle_active_run(
                client=self.client,
                runs=self.runs,
                runtime=self.runtime,
                item=item,
                local=local,
                live=live,
                run_id=run_id,
                live_state=state,
                live_phase=phase,
                live_pid=pid,
                accepted_until=self.grant(item),
                expiry_cache=self.expiry,
                already_stopped=self.stopped,
                desired_active_run_ids=self.active,
                release_upgrade_fn=self.confirmed.add,
                clock_fn=monotonic,
            )
            if starting is not None:
                self.starting |= starting
                self.windows.append((item, run_id))

    def start(self, item: Assignment, local: RunRecord | None, run_id: str | None) -> None:
        if local and local.reason_code == ReasonCode.MODEL_CAPACITY_EXCEEDED:
            if local.sha256 == item.sha256:
                report_start_failure(self.client, self.runs, item, local)
            return
        until = self.grant(item)
        if item.runId and local and local.run_id == item.runId:
            until = local.lease_until
        deadline = parse_iso_utc(until)
        if deadline is None or deadline <= datetime.now(UTC):
            return
        if self.inbox.digest(item.assignmentId, item.taskVersion) != item.sha256:
            return
        raw = self.inbox.get_spec(item.assignmentId, item.taskVersion)
        if raw is None:
            return
        spec = json.loads(raw.decode("utf-8"))
        if not isinstance(spec, dict):
            return
        valid_until, windows = self.client.fetch_windows(item)
        self.starting |= start_new_run(
            client=self.client,
            runs=self.runs,
            runtime=self.runtime,
            item=item,
            local=local,
            run_id=run_id,
            spec_obj=spec,
            windows=windows,
            valid_until=valid_until,
            started_lease_until=until,
            expiry_cache=self.expiry,
            already_stopped=self.stopped,
            desired_active_run_ids=self.active,
            release_upgrade_fn=self.confirmed.add,
            clock_fn=monotonic,
        )


def _lease_priority(local: RunRecord | None, live: dict[str, Any]) -> tuple[bool, datetime]:
    terminal = live.get("actualState", RunState.PREPARING) not in ACTIVE_RUNTIME_STATES
    deadline = parse_iso_utc(local.lease_until) if local else None
    return terminal, deadline or datetime.min.replace(tzinfo=UTC)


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
    scenarios: dict[str, str] | None = None,
    start_cursor: StartCursor | None = None,
) -> ReconcileOutcome:
    try:
        live_list = runtime.list_runs()
    except RuntimeUnavailable as exc:
        log_runtime_error(LOG, "Runtime unavailable during run reconciliation", exc)
        return ReconcileOutcome(has_starting_workers=False)

    work = _RunRound(
        client,
        inbox,
        runs,
        runtime,
        set(stopped_run_ids or ()),
        windows_expiry if windows_expiry is not None else {},
        scenarios,
        accepted_leases,
    )
    work.reconcile(inventory, live_list)
    cursor = start_cursor or StartCursor()
    budget = min(8, client.settings.lease_renew_interval_seconds)
    for item, local, run_id in cursor.take(work.starts, budget):
        with _assignment_io(item, "start"):
            work.start(item, local, run_id)

    protected_runs, protected_keys = _pending_upgrades(
        inventory, work.confirmed, live_list, client.instance
    )
    stop_orphaned_and_retired(
        live_list=live_list,
        instance=client.instance,
        runtime=runtime,
        runs=runs,
        inbox=inbox,
        inventory_keys={(item.assignmentId, item.taskVersion) for item in inventory},
        desired_active_run_ids=work.active,
        already_stopped=work.stopped,
        upgrade_protected_run_ids=protected_runs,
        upgrade_protected_keys=protected_keys,
        expiry_cache=work.expiry,
    )
    return ReconcileOutcome(has_starting_workers=work.starting or cursor.next_key is not None)
