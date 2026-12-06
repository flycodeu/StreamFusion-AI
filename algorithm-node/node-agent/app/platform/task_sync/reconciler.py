"""Reconciles accepted platform assignments with local algorithm-runtime worker runs."""

from __future__ import annotations

import json
import logging
import re
from collections.abc import Sequence
from dataclasses import dataclass
from datetime import UTC, datetime
from time import monotonic
from typing import Any
from uuid import uuid4

from app.platform.task_sync.models import Assignment
from app.platform.transport.client import PlatformClient, RejectedRequest
from app.supervision.runtime_client import RuntimeClient, RuntimeRejected, RuntimeUnavailable
from app.tasks.inbox.repository import TaskInbox
from app.tasks.runs.repository import RunRecord, RunRepository

LOG = logging.getLogger("streamfusion.task_sync.reconciler")

ACTIVE_RUNTIME_STATES = frozenset(
    {"PREPARING", "CONNECTING", "RUNNING", "DEGRADED", "RECONNECTING"}
)
STARTING_RUNTIME_STATES = frozenset({"PREPARING", "CONNECTING"})
RENEWABLE_RUNTIME_STATES = frozenset({"RUNNING", "DEGRADED"})
REASON_CODE_RE = re.compile(r"^[A-Z][A-Z0-9_]{0,63}$")
WINDOW_REFRESH_MARGIN_SECONDS = 15.0


@dataclass(frozen=True)
class StopOutcome:
    stopped_run_ids: set[str]
    handled_keys: set[tuple[str, int]]


@dataclass(frozen=True)
class ReconcileOutcome:
    has_starting_workers: bool = False


def _utc_now() -> str:
    return datetime.now(UTC).isoformat().replace("+00:00", "Z")


def _safe_reason(raw: object, fallback: str = "WORKER_CRASHED") -> str:
    if isinstance(raw, str) and REASON_CODE_RE.fullmatch(raw):
        return raw
    return fallback


def _safe_pid(value: object) -> int | None:
    if isinstance(value, int) and not isinstance(value, bool) and value > 0:
        return value
    return None


def _safe_str(value: object) -> str | None:
    return str(value) if isinstance(value, str) and value else None


def _parse_iso_ts(value: str | None) -> datetime | None:
    if not value:
        return None
    try:
        parsed = datetime.fromisoformat(value.replace("Z", "+00:00"))
    except ValueError:
        return None
    return parsed if parsed.tzinfo is not None else None


def _log_runtime_error(prefix: str, exc: RuntimeUnavailable, **ctx: object) -> None:
    detail = f" status={exc.status}" if isinstance(exc, RuntimeRejected) else ""
    parts = " ".join(f"{k}={v}" for k, v in ctx.items())
    LOG.warning(
        "%s%s error=%s%s",
        prefix,
        (" " + parts) if parts else "",
        type(exc).__name__,
        detail,
    )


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
        if item.desiredState != "STOPPED":
            continue
        local = runs.get(item.assignmentId, item.taskVersion)
        target_run_id = item.runId or (local.run_id if local else None)
        if target_run_id is not None:
            try:
                runtime.stop_run(target_run_id)
                stopped_run_ids.add(target_run_id)
            except RuntimeUnavailable as exc:
                _log_runtime_error(
                    "Failed to stop runtime worker before confirming STOPPED",
                    exc,
                    taskId=item.taskId,
                    runId=target_run_id,
                )
                continue
        if item.runId is not None or local is not None:
            try:
                client.report(item, "STOPPED", run_id=item.runId)
            except RejectedRequest as exc:
                if exc.status not in (404, 409):
                    raise
            runs.delete(item.assignmentId, item.taskVersion)
            inbox.discard(item.assignmentId, item.taskVersion)
            handled_keys.add((item.assignmentId, item.taskVersion))
    return StopOutcome(stopped_run_ids=stopped_run_ids, handled_keys=handled_keys)


def _should_refresh_windows(
    run_id: str,
    windows_expiry: dict[str, str | None],
) -> bool:
    valid_until_str = windows_expiry.get(run_id)
    if not valid_until_str:
        return False
    valid_until = _parse_iso_ts(valid_until_str)
    if valid_until is None:
        return False
    remaining = (valid_until - datetime.now(UTC)).total_seconds()
    return remaining <= WINDOW_REFRESH_MARGIN_SECONDS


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

    inventory_keys: set[tuple[str, int]] = set()
    for item in inventory:
        inventory_keys.add((item.assignmentId, item.taskVersion))

    # Protect active older versions of an assignment during in-place version upgrade until
    # the newer version reaches RUNNING and reports to Platform (make-before-break).
    upgrade_protected_by_item: dict[tuple[str, int], list[tuple[str, str, int]]] = {}
    upgrade_protected_run_ids: set[str] = set()
    upgrade_protected_keys: set[tuple[str, int]] = set()

    for item in inventory:
        if item.desiredState != "RUNNING":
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
                bucket = upgrade_protected_by_item.setdefault(
                    (item.assignmentId, item.taskVersion), []
                )
                bucket.append(triple)
                upgrade_protected_run_ids.add(live_run_id)
                upgrade_protected_keys.add((str(live_aid), live_ver))

    desired_active_run_ids: set[str] = set()
    has_starting_workers = False

    def _release_upgrade_protection(key: tuple[str, int]) -> None:
        for old_run_id, old_aid, old_ver in upgrade_protected_by_item.pop(key, ()):
            upgrade_protected_run_ids.discard(old_run_id)
            upgrade_protected_keys.discard((old_aid, old_ver))

    for item in inventory:
        if item.desiredState != "RUNNING":
            continue
        if item.state not in {"PENDING_SYNC", "ACCEPTED", "RUNNING"}:
            continue
        if inbox.digest(item.assignmentId, item.taskVersion) != item.sha256:
            continue

        local = runs.get(item.assignmentId, item.taskVersion)
        accepted_until = (accepted_leases or {}).get((item.assignmentId, item.taskVersion))
        if local is not None and local.epoch != item.assignmentEpoch:
            try:
                runtime.stop_run(local.run_id)
                already_stopped.add(local.run_id)
            except RuntimeUnavailable:
                pass
            runs.delete(item.assignmentId, item.taskVersion)
            local = None

        run_id = item.runId or (local.run_id if local else None)
        live = live_by_id.get(run_id) if run_id else None

        if live is not None:
            live_state = str(live.get("actualState") or "PREPARING")
            live_phase = str(live.get("phase") or "UNKNOWN")
            live_pid = _safe_pid(live.get("pid"))

            if live_state == "STOPPING":
                has_starting_workers = True
                runs.upsert(
                    RunRecord(
                        assignment_id=item.assignmentId,
                        version=item.taskVersion,
                        task_id=item.taskId,
                        epoch=item.assignmentEpoch,
                        sha256=item.sha256,
                        instance=client.instance,
                        run_id=str(live["runId"]),
                        actual_state="STOPPING",
                        phase=live_phase,
                        worker_pid=live_pid,
                        lease_until=local.lease_until if local else None,
                        last_renewed_at=local.last_renewed_at if local else 0.0,
                        reason_code=local.reason_code if local else None,
                        message=_safe_str(live.get("message")),
                        reported_running=local.reported_running if local else bool(item.runId),
                        reported_terminal=local.reported_terminal if local else False,
                        updated_at=_utc_now(),
                    )
                )
                continue

            if live_state == "STOPPED":
                # Do not loop start_run on an already-stopped runId.
                if item.runId is not None or (local is not None and local.reported_running):
                    platform_run_id = item.runId or (local.run_id if local else None)
                    already_reported = local.reported_terminal if local else False
                    if not already_reported:
                        try:
                            client.report(
                                item,
                                "FAILED",
                                _safe_reason(live.get("reasonCode")),
                                run_id=platform_run_id,
                            )
                            already_reported = True
                        except RejectedRequest as exc:
                            if exc.status in (404, 409):
                                already_reported = True
                            else:
                                raise
                    runs.upsert(
                        RunRecord(
                            assignment_id=item.assignmentId,
                            version=item.taskVersion,
                            task_id=item.taskId,
                            epoch=item.assignmentEpoch,
                            sha256=item.sha256,
                            instance=client.instance,
                            run_id=str(live["runId"]),
                            actual_state="FAILED",
                            phase="STOPPED_UNEXPECTEDLY",
                            worker_pid=None,
                            lease_until=local.lease_until if local else None,
                            last_renewed_at=local.last_renewed_at if local else 0.0,
                            reason_code=_safe_reason(live.get("reasonCode")),
                            message=_safe_str(live.get("message")) or "worker stopped unexpectedly",
                            reported_running=True,
                            reported_terminal=already_reported,
                            updated_at=_utc_now(),
                        )
                    )
                    continue
                # Never reached RUNNING on Platform -> mint a fresh runId below.
                runs.delete(item.assignmentId, item.taskVersion)
                local = None
                run_id = None
                live = None

            if live is not None and live_state == "FAILED":
                reason = _safe_reason(live.get("reasonCode"), "WORKER_CRASHED")
                platform_run_id = item.runId or (
                    local.run_id if local and local.reported_running else None
                )
                already_reported = local.reported_terminal if local else False
                if not already_reported:
                    try:
                        client.report(item, "FAILED", reason, run_id=platform_run_id)
                        already_reported = True
                    except RejectedRequest as exc:
                        if exc.status in (404, 409):
                            already_reported = True
                        else:
                            raise
                runs.upsert(
                    RunRecord(
                        assignment_id=item.assignmentId,
                        version=item.taskVersion,
                        task_id=item.taskId,
                        epoch=item.assignmentEpoch,
                        sha256=item.sha256,
                        instance=client.instance,
                        run_id=str(live["runId"]),
                        actual_state="FAILED",
                        phase=live_phase,
                        worker_pid=live_pid,
                        lease_until=local.lease_until if local else None,
                        last_renewed_at=local.last_renewed_at if local else 0.0,
                        reason_code=reason,
                        message=_safe_str(live.get("message")),
                        reported_running=local.reported_running if local else bool(item.runId),
                        reported_terminal=already_reported,
                        updated_at=_utc_now(),
                    )
                )
                continue

            if live is not None and live_state in ACTIVE_RUNTIME_STATES:
                assert run_id is not None
                if live_state in STARTING_RUNTIME_STATES:
                    has_starting_workers = True
                reported_running = bool(item.runId) or (local.reported_running if local else False)
                last_renewed = local.last_renewed_at if local else 0.0
                previous_lease = local.lease_until if local else None
                lease_until = accepted_until or previous_lease
                now_mono = monotonic()
                need_report = live_state in RENEWABLE_RUNTIME_STATES and (
                    not reported_running
                    or item.state != "RUNNING"
                    or (now_mono - last_renewed) >= client.settings.lease_renew_interval_seconds
                )
                if need_report:
                    try:
                        receipt = client.report(item, "RUNNING", run_id=run_id)
                        reported_running = True
                        last_renewed = now_mono
                        lease_until = (
                            _safe_str(receipt.get("leaseExpiresAt"))
                            or _safe_str(receipt.get("leaseUntil"))
                            or lease_until
                        )
                    except RejectedRequest as exc:
                        if exc.status in (404, 409):
                            LOG.warning(
                                "RUNNING receipt conflict; stopping stale worker "
                                "taskId=%s runId=%s status=%d",
                                item.taskId,
                                run_id,
                                exc.status,
                            )
                            try:
                                runtime.stop_run(run_id)
                                already_stopped.add(run_id)
                            except RuntimeUnavailable:
                                pass
                            expiry_cache.pop(run_id, None)
                            runs.delete(item.assignmentId, item.taskVersion)
                            continue
                        raise

                if lease_until and lease_until != previous_lease:
                    try:
                        runtime.renew_lease(run_id, lease_until)
                    except RuntimeUnavailable as exc:
                        _log_runtime_error("Runtime lease update failed", exc, runId=run_id)
                        desired_active_run_ids.add(run_id)
                        continue

                if live_state in RENEWABLE_RUNTIME_STATES and reported_running:
                    _release_upgrade_protection((item.assignmentId, item.taskVersion))

                if _should_refresh_windows(run_id, expiry_cache):
                    try:
                        new_valid_until, new_windows = client.fetch_windows(item)
                    except RejectedRequest as exc:
                        if exc.status not in (404, 409):
                            raise
                    else:
                        expiry_cache[run_id] = new_valid_until
                        try:
                            runtime.update_windows(run_id, new_windows)
                        except RuntimeUnavailable as exc:
                            _log_runtime_error(
                                "Failed to push refreshed observation windows",
                                exc,
                                taskId=item.taskId,
                                runId=run_id,
                            )

                desired_active_run_ids.add(run_id)
                runs.upsert(
                    RunRecord(
                        assignment_id=item.assignmentId,
                        version=item.taskVersion,
                        task_id=item.taskId,
                        epoch=item.assignmentEpoch,
                        sha256=item.sha256,
                        instance=client.instance,
                        run_id=run_id,
                        actual_state=live_state,
                        phase=live_phase,
                        worker_pid=live_pid,
                        lease_until=lease_until,
                        last_renewed_at=last_renewed,
                        reason_code=None,
                        message=_safe_str(live.get("message")),
                        reported_running=reported_running,
                        reported_terminal=False,
                        updated_at=_utc_now(),
                    )
                )
                continue

        # Not active on runtime yet (or runtime restarted). Skip if already terminally reported.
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
        deadline = _parse_iso_ts(started_lease_until)
        if deadline is None or deadline <= datetime.now(UTC):
            continue
        try:
            valid_until, windows = client.fetch_windows(item)
        except RejectedRequest as exc:
            if exc.status in (404, 409):
                continue
            raise

        try:
            stream_url: str | None = client.fetch_stream(item)
        except RejectedRequest as exc:
            if exc.status == 403:
                platform_run_id = item.runId or (
                    local.run_id if local and local.reported_running else None
                )
                try:
                    client.report(item, "FAILED", "STREAM_FORBIDDEN", run_id=platform_run_id)
                except RejectedRequest as report_exc:
                    if report_exc.status not in (404, 409):
                        raise
                runs.upsert(
                    RunRecord(
                        assignment_id=item.assignmentId,
                        version=item.taskVersion,
                        task_id=item.taskId,
                        epoch=item.assignmentEpoch,
                        sha256=item.sha256,
                        instance=client.instance,
                        run_id=run_id or str(uuid4()),
                        actual_state="FAILED",
                        phase="STREAM_FORBIDDEN",
                        worker_pid=None,
                        lease_until=None,
                        last_renewed_at=0.0,
                        reason_code="STREAM_FORBIDDEN",
                        message="node is not authorized for credentialed stream delivery",
                        reported_running=bool(platform_run_id),
                        reported_terminal=True,
                        updated_at=_utc_now(),
                    )
                )
                continue
            if exc.status in (404, 409):
                continue
            raise
        except ValueError:
            LOG.warning("Platform returned empty streamUrl taskId=%s", item.taskId)
            continue

        next_run_id = item.runId or str(uuid4())
        try:
            started = runtime.start_run(
                {
                    "runId": next_run_id,
                    "agentInstanceId": client.instance,
                    "assignmentId": item.assignmentId,
                    "taskId": item.taskId,
                    "taskVersion": item.taskVersion,
                    "assignmentEpoch": item.assignmentEpoch,
                    "sha256": item.sha256,
                    "spec": spec_obj,
                    "streamUrl": stream_url,
                    "windows": windows,
                    "leaseExpiresAt": started_lease_until,
                }
            )
        except RuntimeRejected as exc:
            if exc.status == 503:
                platform_run_id = item.runId or (
                    local.run_id if local and local.reported_running else None
                )
                try:
                    client.report(item, "FAILED", "CAPACITY_EXCEEDED", run_id=platform_run_id)
                except RejectedRequest as report_exc:
                    if report_exc.status not in (404, 409):
                        raise
                runs.upsert(
                    RunRecord(
                        assignment_id=item.assignmentId,
                        version=item.taskVersion,
                        task_id=item.taskId,
                        epoch=item.assignmentEpoch,
                        sha256=item.sha256,
                        instance=client.instance,
                        run_id=next_run_id,
                        actual_state="FAILED",
                        phase="CAPACITY_EXCEEDED",
                        worker_pid=None,
                        lease_until=None,
                        last_renewed_at=0.0,
                        reason_code="CAPACITY_EXCEEDED",
                        message="runtime worker capacity reached",
                        reported_running=bool(platform_run_id),
                        reported_terminal=True,
                        updated_at=_utc_now(),
                    )
                )
            else:
                _log_runtime_error(
                    "Runtime rejected start_run",
                    exc,
                    taskId=item.taskId,
                    runId=next_run_id,
                )
            continue
        except RuntimeUnavailable as exc:
            _log_runtime_error(
                "Runtime unavailable starting worker",
                exc,
                taskId=item.taskId,
                runId=next_run_id,
            )
            continue
        finally:
            stream_url = None

        started_state = str(started.get("actualState") or "PREPARING")
        started_phase = str(started.get("phase") or "STARTING")
        started_pid = _safe_pid(started.get("pid"))
        if started_state in STARTING_RUNTIME_STATES:
            has_starting_workers = True
        desired_active_run_ids.add(next_run_id)
        if valid_until:
            expiry_cache[next_run_id] = valid_until

        reported_running = bool(item.runId)
        last_renewed = 0.0
        record_msg = _safe_str(started.get("message"))

        # Persist run_id BEFORE reporting RUNNING to Platform so crashes never lose the run_id.
        runs.upsert(
            RunRecord(
                assignment_id=item.assignmentId,
                version=item.taskVersion,
                task_id=item.taskId,
                epoch=item.assignmentEpoch,
                sha256=item.sha256,
                instance=client.instance,
                run_id=next_run_id,
                actual_state=started_state,
                phase=started_phase,
                worker_pid=started_pid,
                lease_until=started_lease_until,
                last_renewed_at=last_renewed,
                reason_code=None,
                message=record_msg,
                reported_running=reported_running,
                reported_terminal=False,
                updated_at=_utc_now(),
            )
        )

        if started_state in RENEWABLE_RUNTIME_STATES:
            try:
                receipt = client.report(item, "RUNNING", run_id=next_run_id)
                reported_running = True
                last_renewed = monotonic()
                started_lease_until = (
                    _safe_str(receipt.get("leaseExpiresAt"))
                    or _safe_str(receipt.get("leaseUntil"))
                    or started_lease_until
                )
                if started_lease_until:
                    try:
                        runtime.renew_lease(next_run_id, started_lease_until)
                    except RuntimeUnavailable as exc:
                        _log_runtime_error("Runtime lease update failed", exc, runId=next_run_id)
                        continue
                runs.upsert(
                    RunRecord(
                        assignment_id=item.assignmentId,
                        version=item.taskVersion,
                        task_id=item.taskId,
                        epoch=item.assignmentEpoch,
                        sha256=item.sha256,
                        instance=client.instance,
                        run_id=next_run_id,
                        actual_state=started_state,
                        phase=started_phase,
                        worker_pid=started_pid,
                        lease_until=started_lease_until,
                        last_renewed_at=last_renewed,
                        reason_code=None,
                        message=record_msg,
                        reported_running=reported_running,
                        reported_terminal=False,
                        updated_at=_utc_now(),
                    )
                )
                _release_upgrade_protection((item.assignmentId, item.taskVersion))
            except RejectedRequest as exc:
                if exc.status in (404, 409):
                    try:
                        runtime.stop_run(next_run_id)
                        already_stopped.add(next_run_id)
                    except RuntimeUnavailable:
                        pass
                    desired_active_run_ids.discard(next_run_id)
                    expiry_cache.pop(next_run_id, None)
                    runs.delete(item.assignmentId, item.taskVersion)
                else:
                    raise

    for live_entry in live_list:
        live_run_id = live_entry.get("runId")
        live_entry_state = live_entry.get("actualState")
        if (
            isinstance(live_run_id, str)
            and live_entry.get("agentInstanceId") == client.instance
            and live_entry_state in ACTIVE_RUNTIME_STATES
            and live_run_id not in desired_active_run_ids
            and live_run_id not in already_stopped
            and live_run_id not in upgrade_protected_run_ids
        ):
            LOG.info("Stopping orphaned runtime worker runId=%s", live_run_id)
            try:
                runtime.stop_run(live_run_id)
                already_stopped.add(live_run_id)
            except RuntimeUnavailable as exc:
                _log_runtime_error("Failed to stop orphaned worker", exc, runId=live_run_id)
                continue
            expiry_cache.pop(live_run_id, None)
            runs.delete_by_run_id(live_run_id)
            live_aid = live_entry.get("assignmentId")
            live_ver = live_entry.get("taskVersion")
            if isinstance(live_aid, str) and isinstance(live_ver, int):
                inbox.discard(live_aid, live_ver)

    # Retired versions must release their admission slots.
    for aid, ver in inbox.list_keys():
        key = (aid, ver)
        if key not in inventory_keys and key not in upgrade_protected_keys:
            runs.delete(aid, ver)
            inbox.discard(aid, ver)

    for run_id in list(expiry_cache):
        if run_id not in desired_active_run_ids and run_id not in upgrade_protected_run_ids:
            expiry_cache.pop(run_id, None)

    return ReconcileOutcome(has_starting_workers=has_starting_workers)
