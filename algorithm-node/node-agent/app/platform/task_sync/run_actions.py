"""Single-assignment state transition handlers and orphan cleanup for platform reconciler."""

from __future__ import annotations

import logging
from collections.abc import Callable
from dataclasses import replace
from datetime import UTC, datetime
from time import monotonic
from typing import Any
from uuid import uuid4

from app.config.settings import Settings
from app.core.enums import (
    ACTIVE_RUNTIME_STATES,
    RENEWABLE_RUNTIME_STATES,
    STARTING_RUNTIME_STATES,
    AssignmentSyncState,
    ReasonCode,
    RunPhase,
    RunState,
)
from app.core.time_utils import parse_iso_utc, safe_pid, utc_now_iso
from app.platform.task_sync.models import Assignment
from app.platform.transport.client import PlatformClient, RejectedRequest
from app.supervision.run_helpers import (
    log_runtime_error,
    make_run_record,
    model_capacity_message,
    safe_non_empty_str,
    safe_reason_code,
)
from app.supervision.runtime_client import RuntimeClient, RuntimeRejected, RuntimeUnavailable
from app.tasks.inbox.repository import TaskInbox
from app.tasks.inference import ensure_inference_policy
from app.tasks.runs.repository import RunRecord, RunRepository
from app.tasks.zlm_bridge import MediaBridgeError, resolve_local_media_runtime

LOG = logging.getLogger("streamfusion.task_sync.reconciler")

WINDOW_REFRESH_MARGIN_SECONDS = 15.0


def should_refresh_windows(
    run_id: str,
    windows_expiry: dict[str, str | None],
) -> bool:
    if run_id not in windows_expiry:
        return True
    valid_until_str = windows_expiry.get(run_id)
    if not valid_until_str:
        return False
    valid_until = parse_iso_utc(valid_until_str)
    if valid_until is None:
        return False
    return (valid_until - datetime.now(UTC)).total_seconds() <= WINDOW_REFRESH_MARGIN_SECONDS


def refresh_windows(
    client: PlatformClient,
    runtime: RuntimeClient,
    item: Assignment,
    run_id: str,
    expiry_cache: dict[str, str | None],
) -> None:
    if not should_refresh_windows(run_id, expiry_cache):
        return
    try:
        new_valid_until, new_windows = client.fetch_windows(item)
    except RejectedRequest as exc:
        if exc.status in (401, 403, 404, 409):
            expiry_cache.pop(run_id, None)
            try:
                runtime.stop_run(run_id)
            except (RuntimeRejected, RuntimeUnavailable):
                LOG.warning(
                    "Revoked observation stop pending taskId=%s runId=%s", item.taskId, run_id
                )
        raise
    try:
        if runtime.update_windows(run_id, new_windows) is not None:
            expiry_cache[run_id] = new_valid_until
    except RuntimeUnavailable as exc:
        log_runtime_error(
            LOG,
            "Failed to push refreshed observation windows",
            exc,
            taskId=item.taskId,
            runId=run_id,
        )


def handle_stopping_run(
    *,
    item: Assignment,
    local: RunRecord | None,
    live: dict[str, Any],
    live_phase: str,
    live_pid: int | None,
    instance: str,
    runs: RunRepository,
) -> None:
    runs.upsert(
        make_run_record(
            assignment_id=item.assignmentId,
            version=item.taskVersion,
            task_id=item.taskId,
            epoch=item.assignmentEpoch,
            sha256=item.sha256,
            instance=instance,
            run_id=str(live["runId"]),
            actual_state=RunState.STOPPING,
            phase=live_phase,
            worker_pid=live_pid,
            lease_until=local.lease_until if local else None,
            last_renewed_at=local.last_renewed_at if local else 0.0,
            reason_code=local.reason_code if local else None,
            message=safe_non_empty_str(live.get("message")),
            reported_running=local.reported_running if local else bool(item.runId),
            reported_terminal=local.reported_terminal if local else False,
        )
    )


def _confirmed_terminal_run(
    client: PlatformClient, item: Assignment, local: RunRecord | None, live: dict[str, Any]
) -> str | None:
    known = item.runId or (local.run_id if local and local.reported_running else None)
    if known:
        if item.runId == live.get("runId") and not (local and local.reported_running):
            client.confirm_result_run(item, known)
        return known
    first = safe_non_empty_str(live.get("firstObservedAt"))
    run_id = safe_non_empty_str(live.get("runId"))
    if not first or not run_id:
        return None
    # Short files can exhaust before reconciliation ever sees the RUNNING phase.
    # The platform still validates the original observation against the granted lease.
    try:
        _report_running(client, item, run_id, None, first)
    except RejectedRequest as exc:
        if exc.status in (400, 404, 409):
            LOG.warning(
                "Historical first frame not accepted taskId=%s runId=%s status=%s",
                item.taskId,
                run_id,
                exc.status,
            )
            return None
        raise
    return run_id


def handle_stopped_run(
    *,
    client: PlatformClient,
    runs: RunRepository,
    item: Assignment,
    local: RunRecord | None,
    live: dict[str, Any],
) -> bool:
    """Handle live STOPPED run; return True if handled terminally, False to restart."""
    platform_run_id = _confirmed_terminal_run(client, item, local, live)
    if not platform_run_id:
        runs.delete(item.assignmentId, item.taskVersion)
        return False

    already_reported = local.reported_terminal if local else False
    reason = safe_reason_code(live.get("reasonCode"), ReasonCode.WORKER_CRASHED.value)
    if not already_reported:
        try:
            client.report(item, RunState.FAILED.value, reason, run_id=platform_run_id)
            already_reported = True
        except RejectedRequest as exc:
            if exc.status in (404, 409):
                already_reported = True
            else:
                raise
    runs.upsert(
        make_run_record(
            assignment_id=item.assignmentId,
            version=item.taskVersion,
            task_id=item.taskId,
            epoch=item.assignmentEpoch,
            sha256=item.sha256,
            instance=client.instance,
            run_id=str(live["runId"]),
            actual_state=RunState.FAILED,
            phase=RunPhase.STOPPED_UNEXPECTEDLY,
            lease_until=local.lease_until if local else None,
            last_renewed_at=local.last_renewed_at if local else 0.0,
            reason_code=reason,
            message=safe_non_empty_str(live.get("message")) or "worker stopped unexpectedly",
            reported_running=True,
            reported_terminal=already_reported,
        )
    )
    return True


def handle_failed_run(
    *,
    client: PlatformClient,
    runs: RunRepository,
    item: Assignment,
    local: RunRecord | None,
    live: dict[str, Any],
    live_phase: str,
    live_pid: int | None,
) -> None:
    reason = safe_reason_code(live.get("reasonCode"), ReasonCode.WORKER_CRASHED.value)
    platform_run_id = _confirmed_terminal_run(client, item, local, live)
    already_reported = local.reported_terminal if local else False
    if not already_reported:
        try:
            client.report(item, RunState.FAILED.value, reason, run_id=platform_run_id)
            already_reported = True
        except RejectedRequest as exc:
            if exc.status in (404, 409):
                already_reported = True
            else:
                raise
    runs.upsert(
        make_run_record(
            assignment_id=item.assignmentId,
            version=item.taskVersion,
            task_id=item.taskId,
            epoch=item.assignmentEpoch,
            sha256=item.sha256,
            instance=client.instance,
            run_id=str(live["runId"]),
            actual_state=RunState.FAILED,
            phase=live_phase,
            worker_pid=live_pid,
            lease_until=local.lease_until if local else None,
            last_renewed_at=local.last_renewed_at if local else 0.0,
            reason_code=reason,
            message=safe_non_empty_str(live.get("message")),
            reported_running=local.reported_running if local else bool(item.runId),
            reported_terminal=already_reported,
        )
    )


def _report_running(
    client: PlatformClient,
    item: Assignment,
    run_id: str,
    lease_until: str | None,
    observed_at: str | None,
) -> str | None:
    if observed_at is not None:
        receipt = client.report(
            item, RunState.RUNNING.value, run_id=run_id, observed_at=observed_at
        )
    else:
        receipt = client.report(item, RunState.RUNNING.value, run_id=run_id)
    if receipt.get("state") == "REVOKING":
        raise RejectedRequest(409, item.address + "/receipts", "SOURCE_CONFIGURATION_CHANGED")
    client.confirm_result_run(item, run_id)
    return (
        safe_non_empty_str(receipt.get("leaseExpiresAt"))
        or safe_non_empty_str(receipt.get("leaseUntil"))
        or lease_until
    )


def _renew_runtime_lease(runtime: RuntimeClient, run_id: str, lease_until: str) -> bool:
    try:
        runtime.renew_lease(run_id, lease_until)
    except (RuntimeUnavailable, RuntimeRejected) as exc:
        log_runtime_error(LOG, "Runtime lease update failed", exc, runId=run_id)
        return False
    return True


def handle_active_run(
    *,
    client: PlatformClient,
    runs: RunRepository,
    runtime: RuntimeClient,
    item: Assignment,
    local: RunRecord | None,
    live: dict[str, Any],
    run_id: str,
    live_state: str,
    live_phase: str,
    live_pid: int | None,
    accepted_until: str | None,
    expiry_cache: dict[str, str | None],
    already_stopped: set[str],
    desired_active_run_ids: set[str],
    release_upgrade_fn: Callable[[tuple[str, int]], None],
    clock_fn: Callable[[], float] = monotonic,
) -> bool | None:
    """Report the worker lease and persist its confirmed RunRecord.

    Return None if the lease was revoked, otherwise whether the worker is starting.
    """
    is_starting = live_state in STARTING_RUNTIME_STATES
    if item.runId == run_id and not (local and local.reported_running):
        client.confirm_result_run(item, run_id)
    reported_running = bool(item.runId) or (local.reported_running if local else False)
    last_renewed = local.last_renewed_at if local else 0.0
    previous_lease = local.lease_until if local else None
    lease_until = accepted_until or previous_lease
    now_mono = clock_fn()
    first_observed = safe_non_empty_str(live.get("firstObservedAt"))
    need_report = (
        live_state in RENEWABLE_RUNTIME_STATES
        and (reported_running or first_observed is not None)
        and (
            not reported_running
            or item.state != AssignmentSyncState.RUNNING
            or (now_mono - last_renewed) >= client.settings.lease_renew_interval_seconds
        )
    )
    if need_report:
        try:
            lease_until = _report_running(
                client, item, run_id, lease_until, None if reported_running else first_observed
            )
            reported_running = True
        except RejectedRequest as exc:
            if exc.status in (404, 409):
                LOG.warning(
                    "Stopping worker after rejected receipt taskId=%s runId=%s status=%d code=%s",
                    item.taskId,
                    run_id,
                    exc.status,
                    exc.code,
                )
                try:
                    runtime.stop_run(run_id)
                    already_stopped.add(run_id)
                except (RuntimeUnavailable, RuntimeRejected):
                    return None
                desired_active_run_ids.discard(run_id)
                expiry_cache.pop(run_id, None)
                runs.delete(item.assignmentId, item.taskVersion)
                return None
            raise

    if lease_until and lease_until != previous_lease:
        if _renew_runtime_lease(runtime, run_id, lease_until):
            if need_report:
                last_renewed = now_mono
        else:
            lease_until = previous_lease
            if need_report:
                last_renewed = 0.0

    if live_state in RENEWABLE_RUNTIME_STATES and reported_running:
        release_upgrade_fn((item.assignmentId, item.taskVersion))

    runs.upsert(
        make_run_record(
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
            message=safe_non_empty_str(live.get("message")),
            reported_running=reported_running,
            reported_terminal=False,
        )
    )
    return is_starting


def _failed_start(
    client: PlatformClient,
    runs: RunRepository,
    item: Assignment,
    attempt: RunRecord,
    reason: ReasonCode,
    message: str,
) -> None:
    failed = replace(
        attempt,
        actual_state=RunState.FAILED.value,
        phase=reason.value,
        reason_code=reason.value,
        message=message,
        lease_until=None,
        reported_terminal=False,
        updated_at=utc_now_iso(),
    )
    if reason == ReasonCode.MODEL_CAPACITY_EXCEEDED:
        # If the receipt is lost, retry the receipt only. A free seat must not turn that
        # retry into an unsolicited restart of an assignment we already declined.
        runs.upsert(failed)
    report_start_failure(client, runs, item, failed)


def report_start_failure(
    client: PlatformClient, runs: RunRepository, item: Assignment, failed: RunRecord
) -> None:
    try:
        client.report(
            item,
            RunState.FAILED.value,
            failed.reason_code,
            run_id=failed.run_id if failed.reported_running else None,
        )
    except RejectedRequest as exc:
        if exc.status not in (404, 409):
            raise
    runs.upsert(replace(failed, reported_terminal=True, updated_at=utc_now_iso()))


def _start_worker(
    client: PlatformClient,
    runs: RunRepository,
    runtime: RuntimeClient,
    item: Assignment,
    attempt: RunRecord,
    spec_obj: dict[str, Any],
    windows: list[dict[str, Any]],
    started_lease_until: str | None,
) -> dict[str, Any] | None:
    next_run_id = attempt.run_id
    try:
        stream_url = client.fetch_stream(item)
    except RejectedRequest as exc:
        if exc.status == 403:
            _failed_start(
                client,
                runs,
                item,
                attempt,
                ReasonCode.STREAM_FORBIDDEN,
                "node is not authorized for credentialed stream delivery",
            )
        elif exc.status not in (404, 409):
            raise
        return None
    except ValueError:
        LOG.warning("Platform returned empty streamUrl taskId=%s", item.taskId)
        return None

    start_payload: dict[str, Any] = {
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
    if isinstance(client.settings, Settings):
        camera = spec_obj.get("camera")
        if isinstance(camera, dict) and camera.get("cameraId"):
            client.pin_result_run(item, next_run_id, str(camera["cameraId"]))
        try:
            media = resolve_local_media_runtime(client.settings)
        except MediaBridgeError:
            media = None
        if media is not None:
            start_payload["previewTarget"] = {
                "pushBaseUrl": media.push_base_url,
                "ffmpegBin": media.ffmpeg_bin,
            }
    # Keep the run id across a lost Runtime reply. The stream URL stays in this call only.
    runs.upsert(attempt)
    try:
        ensure_inference_policy(runtime)
        return runtime.start_run(start_payload)
    except RuntimeRejected as exc:
        if exc.code == ReasonCode.MODEL_CAPACITY_EXCEEDED:
            _failed_start(
                client,
                runs,
                item,
                attempt,
                ReasonCode.MODEL_CAPACITY_EXCEEDED,
                model_capacity_message(exc),
            )
        elif exc.status == 503:
            _failed_start(
                client,
                runs,
                item,
                attempt,
                ReasonCode.CAPACITY_EXCEEDED,
                "runtime worker capacity reached",
            )
        else:
            log_runtime_error(
                LOG, "Runtime rejected start_run", exc, taskId=item.taskId, runId=next_run_id
            )
    except RuntimeUnavailable as exc:
        log_runtime_error(
            LOG, "Runtime unavailable starting worker", exc, taskId=item.taskId, runId=next_run_id
        )
    return None


def start_new_run(
    *,
    client: PlatformClient,
    runs: RunRepository,
    runtime: RuntimeClient,
    item: Assignment,
    local: RunRecord | None,
    run_id: str | None,
    spec_obj: dict[str, Any],
    windows: list[dict[str, Any]],
    valid_until: str | None,
    started_lease_until: str | None,
    expiry_cache: dict[str, str | None],
    already_stopped: set[str],
    desired_active_run_ids: set[str],
    release_upgrade_fn: Callable[[tuple[str, int]], None],
    clock_fn: Callable[[], float] = monotonic,
) -> bool:
    """Fetch streamUrl, start worker on Runtime, persist RunRecord, and report RUNNING."""
    next_run_id = item.runId or run_id or str(uuid4())
    attempt = make_run_record(
        assignment_id=item.assignmentId,
        version=item.taskVersion,
        task_id=item.taskId,
        epoch=item.assignmentEpoch,
        sha256=item.sha256,
        instance=client.instance,
        run_id=next_run_id,
        actual_state=RunState.PENDING_START,
        phase=RunPhase.PENDING_START,
        lease_until=local.lease_until if local else None,
        reported_running=bool(item.runId) or (local.reported_running if local else False),
    )
    started = _start_worker(
        client, runs, runtime, item, attempt, spec_obj, windows, started_lease_until
    )
    if started is None:
        return False

    started_state = str(started.get("actualState") or RunState.PREPARING.value)
    started_phase = str(started.get("phase") or RunPhase.STARTING.value)
    started_pid = safe_pid(started.get("pid"))
    is_starting = started_state in STARTING_RUNTIME_STATES
    desired_active_run_ids.add(next_run_id)
    expiry_cache[next_run_id] = valid_until

    # Persist run_id BEFORE reporting RUNNING to Platform so crashes never lose the run_id.
    record = replace(
        attempt,
        actual_state=started_state,
        phase=started_phase,
        worker_pid=started_pid,
        lease_until=started_lease_until,
        message=safe_non_empty_str(started.get("message")),
        reported_running=bool(item.runId),
        updated_at=utc_now_iso(),
    )
    runs.upsert(record)

    first_observed = safe_non_empty_str(started.get("firstObservedAt"))
    if started_state in RENEWABLE_RUNTIME_STATES and (item.runId or first_observed):
        try:
            started_lease_until = _report_running(
                client,
                item,
                next_run_id,
                started_lease_until,
                None if item.runId else first_observed,
            )
            confirmed = started_lease_until and _renew_runtime_lease(
                runtime, next_run_id, started_lease_until
            )
            runs.upsert(
                replace(
                    record,
                    lease_until=started_lease_until if confirmed else record.lease_until,
                    last_renewed_at=clock_fn() if confirmed else 0.0,
                    reported_running=True,
                    updated_at=utc_now_iso(),
                )
            )
            release_upgrade_fn((item.assignmentId, item.taskVersion))
        except RejectedRequest as exc:
            if exc.status in (404, 409):
                try:
                    runtime.stop_run(next_run_id)
                    already_stopped.add(next_run_id)
                except (RuntimeUnavailable, RuntimeRejected):
                    return is_starting
                desired_active_run_ids.discard(next_run_id)
                expiry_cache.pop(next_run_id, None)
                runs.delete(item.assignmentId, item.taskVersion)
            else:
                raise
    return is_starting


def stop_orphaned_and_retired(
    *,
    live_list: list[dict[str, Any]],
    instance: str,
    runtime: RuntimeClient,
    runs: RunRepository,
    inbox: TaskInbox,
    inventory_keys: set[tuple[str, int]],
    desired_active_run_ids: set[str],
    already_stopped: set[str],
    upgrade_protected_run_ids: set[str],
    upgrade_protected_keys: set[tuple[str, int]],
    expiry_cache: dict[str, str | None],
) -> None:
    for live_entry in live_list:
        live_run_id = live_entry.get("runId")
        live_entry_state = live_entry.get("actualState")
        if (
            isinstance(live_run_id, str)
            and live_entry.get("agentInstanceId") == instance
            and live_entry_state in ACTIVE_RUNTIME_STATES
            and live_run_id not in desired_active_run_ids
            and live_run_id not in already_stopped
            and live_run_id not in upgrade_protected_run_ids
        ):
            LOG.info("Stopping orphaned runtime worker runId=%s", live_run_id)
            try:
                runtime.stop_run(live_run_id)
                already_stopped.add(live_run_id)
            except (RuntimeUnavailable, RuntimeRejected) as exc:
                log_runtime_error(LOG, "Failed to stop orphaned worker", exc, runId=live_run_id)
                continue
            expiry_cache.pop(live_run_id, None)
            runs.delete_by_run_id(live_run_id)
            live_aid = live_entry.get("assignmentId")
            live_ver = live_entry.get("taskVersion")
            if isinstance(live_aid, str) and isinstance(live_ver, int):
                inbox.discard(live_aid, live_ver)

    for aid, ver in inbox.list_keys():
        key = (aid, ver)
        if key not in inventory_keys and key not in upgrade_protected_keys:
            runs.delete(aid, ver)
            inbox.discard(aid, ver)

    for run_id in list(expiry_cache):
        if run_id not in desired_active_run_ids and run_id not in upgrade_protected_run_ids:
            expiry_cache.pop(run_id, None)
