"""Standalone supervision loop and lifecycle helpers for node-local tasks."""

from __future__ import annotations

import asyncio
import json
import logging
import threading
from datetime import UTC, datetime, timedelta
from time import monotonic
from typing import Any
from uuid import uuid4

from django.db import DatabaseError

from app.archive.uploader import enforce_staging_quota, process_pending_images
from app.config.settings import Settings
from app.core.enums import (
    ACTIVE_RUNTIME_STATES,
    TERMINAL_RUNTIME_STATES,
    DesiredState,
    ErrorCode,
    ReasonCode,
    RunPhase,
    RunState,
)
from app.core.errors import NodeApiError
from app.core.time_utils import parse_iso_utc, safe_pid, utc_now_iso
from app.supervision.run_helpers import (
    make_run_record,
    model_capacity_message,
    prefer_live_run,
    stop_active_runs_for_assignment,
)
from app.supervision.runtime_client import RuntimeClient, RuntimeRejected, RuntimeUnavailable
from app.tasks.capacity import node_limit, reserve_local
from app.tasks.db import db_session
from app.tasks.inference import ensure_inference_policy
from app.tasks.local.crypto import decrypt_source
from app.tasks.local.models import LocalTask
from app.tasks.local.spec import build_runtime_spec, compute_windows
from app.tasks.local.upload import cleanup_unreferenced_uploaded_videos
from app.tasks.runs.repository import RunRecord, RunRepository
from app.tasks.zlm_bridge import MediaBridgeError, resolve_local_media_runtime

LOG = logging.getLogger("streamfusion.local_tasks")

LOCAL_INSTANCE = f"local-{uuid4().hex[:12]}"
_LOCAL_LOCK = threading.Lock()
_WINDOW_REFRESH_AFTER: dict[str, datetime] = {}
_ACTIVE_STATES = ACTIVE_RUNTIME_STATES


class CapacityExceededError(NodeApiError, RuntimeError):
    def __init__(self, message: str, record: RunRecord | None = None) -> None:
        self.record = record
        code = ErrorCode.MODEL_CAPACITY_EXCEEDED if record else ErrorCode.CAPACITY_EXCEEDED
        super().__init__(code, message, status=503)


def _utc_now() -> str:
    return utc_now_iso()


def _local_assignment_id(task_id: int) -> str:
    return f"local-{task_id}"


def _parse_config(task: LocalTask) -> dict[str, Any]:
    parsed = json.loads(task.config_json)
    return parsed if isinstance(parsed, dict) else {}


def _next_window_refresh_at(windows: list[dict[str, str]], now_utc: datetime) -> datetime:
    last_end: datetime | None = None
    for win in windows:
        parsed = parse_iso_utc(win.get("end"))
        if parsed is None:
            continue
        if last_end is None or parsed > last_end:
            last_end = parsed
    if last_end is None:
        return now_utc + timedelta(minutes=5)
    remaining = (last_end - now_utc).total_seconds()
    return now_utc + timedelta(seconds=max(30.0, min(6 * 3600.0, remaining * 0.5)))


def _prefer_live_run(
    current: dict[str, Any] | None,
    candidate: dict[str, Any],
) -> dict[str, Any]:
    return prefer_live_run(current, candidate)


def _safe_pid(value: object) -> int | None:
    return safe_pid(value)


def _upsert_run_from_live(
    runs: RunRepository,
    task: LocalTask,
    live: dict[str, Any],
    spec_sha: str,
) -> RunRecord:
    rec = make_run_record(
        assignment_id=_local_assignment_id(task.id),
        version=int(task.version),
        task_id=_local_assignment_id(task.id),
        epoch=1,
        sha256=str(live.get("sha256") or spec_sha),
        instance=str(live.get("agentInstanceId") or LOCAL_INSTANCE),
        run_id=str(live["runId"]),
        actual_state=str(live.get("actualState") or RunState.PREPARING.value),
        phase=str(live.get("phase") or RunPhase.STARTING.value),
        worker_pid=_safe_pid(live.get("pid")),
        reason_code=live.get("reasonCode") if isinstance(live.get("reasonCode"), str) else None,
        message=live.get("message") if isinstance(live.get("message"), str) else None,
    )
    runs.upsert(rec)
    return rec


def start_local_task(
    settings: Settings,
    task: LocalTask,
    *,
    runtime: RuntimeClient | None = None,
    runs: RunRepository | None = None,
) -> RunRecord:
    """Validate slot capacity and start (or restart) a local task worker on Runtime."""
    rt = runtime or RuntimeClient(settings)
    run_store = runs or RunRepository()
    aid = _local_assignment_id(task.id)

    with _LOCAL_LOCK:
        # Manual start and reconciliation may race. Reuse an already active matching run.
        for live in rt.list_runs():
            if live.get("assignmentId") != aid or live.get("actualState") not in _ACTIVE_STATES:
                continue
            if (
                live.get("taskVersion") == task.version
                and live.get("agentInstanceId") == LOCAL_INSTANCE
            ):
                previous = run_store.get(aid, int(task.version))
                if previous and previous.run_id == live.get("runId"):
                    return previous
            rt.stop_run(str(live["runId"]))
            _WINDOW_REFRESH_AFTER.pop(str(live["runId"]), None)

        caps = rt.capabilities()
        if caps.get("availableSlots") == 0:
            raise CapacityExceededError("节点并发任务数已达上限，请先停止其他运行中任务后再试")

        raw_url = decrypt_source(settings, task.source_encrypted)
        config = _parse_config(task)
        anchor = task.updated_at or task.created_at
        spec, sha = build_runtime_spec(
            task.id,
            task.name,
            int(task.version),
            task.source_display,
            config,
            source_type=task.source_type,
            schedule_anchor=anchor,
        )
        windows = compute_windows(spec, anchor_utc=anchor)
        run_id = str(uuid4())
        preview_target: dict[str, str] | None = None
        try:
            media = resolve_local_media_runtime(settings)
            preview_target = {
                "pushBaseUrl": media.push_base_url,
                "ffmpegBin": media.ffmpeg_bin,
            }
        except MediaBridgeError:
            preview_target = None

        payload: dict[str, Any] = {
            "runId": run_id,
            "agentInstanceId": LOCAL_INSTANCE,
            "assignmentId": aid,
            "taskId": aid,
            "taskVersion": int(task.version),
            "assignmentEpoch": 1,
            "sha256": sha,
            "spec": spec,
            "streamUrl": raw_url,
            "leaseExpiresAt": None,
            "windows": windows,
        }
        if preview_target is not None:
            payload["previewTarget"] = preview_target
        try:
            ensure_inference_policy(rt)
            with reserve_local(aid, node_limit(settings.max_tasks, caps.get("maxTasks"))) as ok:
                if not ok:
                    raise CapacityExceededError("节点名额已被本地或平台任务占用")
                started = rt.start_run(payload)
                _WINDOW_REFRESH_AFTER[run_id] = _next_window_refresh_at(windows, datetime.now(UTC))
                return _upsert_run_from_live(run_store, task, started, sha)
        except RuntimeRejected as exc:
            if exc.code == ReasonCode.MODEL_CAPACITY_EXCEEDED:
                message = model_capacity_message(exc)
                denied = make_run_record(
                    assignment_id=aid,
                    version=int(task.version),
                    task_id=aid,
                    epoch=1,
                    sha256=sha,
                    instance=LOCAL_INSTANCE,
                    run_id="",
                    actual_state=RunState.FAILED,
                    phase=RunPhase.MODEL_CAPACITY_EXCEEDED,
                    reason_code=ReasonCode.MODEL_CAPACITY_EXCEEDED,
                    message=message,
                )
                run_store.upsert(denied)
                # The UI exposes manual start when desired state is STOPPED. Also prevent
                # an Agent restart from automatically retrying this declined task.
                with db_session():
                    LocalTask.objects.filter(id=task.id, version=task.version).update(
                        desired_state=DesiredState.STOPPED.value
                    )
                raise CapacityExceededError(message, denied) from None
            if exc.status == 503:
                raise CapacityExceededError(
                    "节点并发任务数已达上限，请先停止其他运行中任务后再试"
                ) from None
            raise
        finally:
            raw_url = ""


def stop_local_task(
    settings: Settings,
    task_id: int,
    *,
    runtime: RuntimeClient | None = None,
    runs: RunRepository | None = None,
    strict: bool = False,
) -> bool:
    rt = runtime or RuntimeClient(settings)
    run_store = runs or RunRepository()
    aid = _local_assignment_id(task_id)

    with _LOCAL_LOCK:
        existing = [rec for key, rec in run_store.list_by_key().items() if key[0] == aid]
        try:
            for run_id in stop_active_runs_for_assignment(rt, aid, active_states=_ACTIVE_STATES):
                _WINDOW_REFRESH_AFTER.pop(run_id, None)
        except RuntimeUnavailable:
            non_terminal = [
                rec for rec in existing if rec.actual_state not in TERMINAL_RUNTIME_STATES
            ]
            if non_terminal:
                for rec in non_terminal:
                    run_store.upsert(
                        make_run_record(
                            assignment_id=rec.assignment_id,
                            version=rec.version,
                            task_id=rec.task_id,
                            epoch=rec.epoch,
                            sha256=rec.sha256,
                            instance=rec.instance,
                            run_id=rec.run_id,
                            actual_state=RunState.STOPPING,
                            phase=RunPhase.STOP_PENDING,
                            worker_pid=rec.worker_pid,
                            lease_until=rec.lease_until,
                            last_renewed_at=rec.last_renewed_at,
                            reason_code=ReasonCode.RUNTIME_UNAVAILABLE,
                            message="Runtime 暂不可达，待连接恢复后停止",
                            reported_running=rec.reported_running,
                            reported_terminal=rec.reported_terminal,
                        )
                    )
                if strict:
                    raise
                return False
            for rec in existing:
                run_store.delete(rec.assignment_id, rec.version)
            return True

        for rec in existing:
            run_store.delete(rec.assignment_id, rec.version)
        return True


def reconcile_local_once(
    settings: Settings,
    *,
    runtime: RuntimeClient | None = None,
    runs: RunRepository | None = None,
) -> None:
    """Reconcile desired LocalTask states with live Runtime runs."""
    rt = runtime or RuntimeClient(settings)
    run_store = runs or RunRepository()

    try:
        with db_session():
            tasks = list(LocalTask.objects.all())
    except DatabaseError:
        return

    try:
        live_list = [
            entry
            for entry in rt.list_runs()
            if str(entry.get("assignmentId") or "").startswith("local-")
        ]
    except RuntimeUnavailable:
        return

    live_by_key: dict[tuple[str, int], dict[str, Any]] = {}
    for entry in live_list:
        aid = str(entry.get("assignmentId") or "")
        ver = entry.get("taskVersion")
        if aid and isinstance(ver, int):
            live_by_key[(aid, ver)] = _prefer_live_run(live_by_key.get((aid, ver)), entry)

    existing_records = run_store.list_by_key()
    desired_running_keys: set[tuple[str, int]] = set()
    stopped_assignments: set[str] = set()
    now_utc = datetime.now(UTC)

    for task in tasks:
        aid = _local_assignment_id(task.id)
        key = (aid, int(task.version))
        live = live_by_key.get(key)
        previous = existing_records.get(key)
        if (
            previous
            and previous.reason_code == ReasonCode.MODEL_CAPACITY_EXCEEDED
            and (live is None or live.get("actualState") in TERMINAL_RUNTIME_STATES)
        ):
            # Retain the rejection for the operator. Only an explicit start may retry it.
            continue

        if task.desired_state != DesiredState.RUNNING:
            has_local_record = any(k[0] == aid for k in existing_records)
            live_active = live is not None and str(live.get("actualState") or "") in _ACTIVE_STATES
            if has_local_record or live_active:
                try:
                    if stop_local_task(settings, task.id, runtime=rt, runs=run_store, strict=False):
                        stopped_assignments.add(aid)
                except RuntimeUnavailable:
                    pass
            continue

        config = _parse_config(task)
        anchor = task.updated_at or task.created_at
        spec, sha = build_runtime_spec(
            task.id,
            task.name,
            int(task.version),
            task.source_display,
            config,
            source_type=task.source_type,
            schedule_anchor=anchor,
        )

        if live is not None:
            state = str(live.get("actualState") or "")
            phase = str(live.get("phase") or "")
            if state == RunState.STOPPED and phase == RunPhase.COMPLETED:
                _upsert_run_from_live(run_store, task, live, sha)
                with db_session():
                    LocalTask.objects.filter(id=task.id, version=task.version).update(
                        desired_state=DesiredState.STOPPED.value
                    )
                _WINDOW_REFRESH_AFTER.pop(str(live.get("runId") or ""), None)
                continue
            if state in _ACTIVE_STATES or state == RunState.STOPPING:
                desired_running_keys.add(key)
                rec = _upsert_run_from_live(run_store, task, live, sha)
                refresh_at = _WINDOW_REFRESH_AFTER.get(rec.run_id)
                if state in _ACTIVE_STATES and (refresh_at is None or now_utc >= refresh_at):
                    windows = compute_windows(spec, anchor_utc=anchor)
                    try:
                        rt.update_windows(rec.run_id, windows)
                    except (RuntimeUnavailable, RuntimeRejected) as exc:
                        LOG.warning(
                            "Failed to refresh local observation windows "
                            "taskId=%d runId=%s error=%s",
                            task.id,
                            rec.run_id,
                            type(exc).__name__,
                        )
                    else:
                        _WINDOW_REFRESH_AFTER[rec.run_id] = _next_window_refresh_at(
                            windows, now_utc
                        )
                continue
            if state == RunState.FAILED:
                _upsert_run_from_live(run_store, task, live, sha)
                continue
            # Live run is STOPPED (stale fenced or unexpected exit) while desired_state is RUNNING:
            # fall through to restart a fresh run.
        else:
            existing_rec = run_store.get(aid, int(task.version))
            if existing_rec is not None and existing_rec.actual_state == RunState.FAILED:
                continue

        desired_running_keys.add(key)
        try:
            start_local_task(settings, task, runtime=rt, runs=run_store)
        except CapacityExceededError as exc:
            if exc.record is not None:
                continue
            run_store.upsert(
                make_run_record(
                    assignment_id=aid,
                    version=int(task.version),
                    task_id=aid,
                    epoch=1,
                    sha256=sha,
                    instance=LOCAL_INSTANCE,
                    run_id="",
                    actual_state=RunState.FAILED,
                    phase=exc.code,
                    reason_code=exc.code,
                    message=str(exc),
                )
            )
        except (RuntimeUnavailable, RuntimeRejected, OSError, ValueError) as exc:
            LOG.warning("Failed to start local taskId=%d error=%s", task.id, exc)

    # Stop orphaned active local runs (e.g. deleted or set to STOPPED).
    for entry in live_list:
        aid = str(entry.get("assignmentId") or "")
        ver = entry.get("taskVersion")
        state = str(entry.get("actualState") or "")
        if (
            aid
            and isinstance(ver, int)
            and state in _ACTIVE_STATES
            and (aid, ver) not in desired_running_keys
            and aid not in stopped_assignments
        ):
            run_id = str(entry.get("runId") or "")
            if run_id:
                try:
                    rt.stop_run(run_id)
                except (RuntimeUnavailable, RuntimeRejected):
                    pass
                _WINDOW_REFRESH_AFTER.pop(run_id, None)


def _startup_local(settings: Settings, rt: RuntimeClient, runs: RunRepository) -> None:
    try:
        runs.initialize_local(LOCAL_INSTANCE)
    except DatabaseError:
        pass
    try:
        rt.fence(LOCAL_INSTANCE, scope="LOCAL")
    except RuntimeUnavailable:
        pass


def _stop_owned_local_runs(rt: RuntimeClient) -> None:
    try:
        for run in rt.list_runs():
            if (
                str(run.get("assignmentId") or "").startswith("local-")
                and run.get("agentInstanceId") == LOCAL_INSTANCE
                and run.get("actualState") in _ACTIVE_STATES
            ):
                rt.stop_run(str(run["runId"]), handover=True)
    except RuntimeUnavailable:
        pass


async def _local_image_upload_loop(settings: Settings) -> None:
    """Upload staged local-task images asynchronously so S3 latency never stalls supervision."""
    next_quota_at = monotonic() + 60.0
    while True:
        await asyncio.sleep(3.0)
        try:
            await asyncio.to_thread(process_pending_images, settings)
            if monotonic() >= next_quota_at:
                next_quota_at = monotonic() + 60.0
                await asyncio.to_thread(enforce_staging_quota, settings)
        except Exception as exc:
            LOG.warning("Local image archive loop error: %s", type(exc).__name__)


async def supervise_local(settings: Settings) -> None:
    rt = RuntimeClient(settings)
    runs = RunRepository()
    await asyncio.to_thread(_startup_local, settings, rt, runs)
    upload_task = asyncio.create_task(
        _local_image_upload_loop(settings),
        name="local-image-upload",
    )
    next_upload_gc = monotonic() + 600.0
    next_policy_check = 0.0
    try:
        while True:
            try:
                await asyncio.to_thread(
                    reconcile_local_once,
                    settings,
                    runtime=rt,
                    runs=runs,
                )
                if monotonic() >= next_policy_check:
                    next_policy_check = monotonic() + 5.0
                    try:
                        await asyncio.to_thread(ensure_inference_policy, rt)
                    except RuntimeUnavailable:
                        LOG.debug("Runtime inference policy unavailable")
                if monotonic() >= next_upload_gc:
                    next_upload_gc = monotonic() + 600.0
                    await asyncio.to_thread(
                        cleanup_unreferenced_uploaded_videos,
                        settings,
                        min_age_seconds=3600.0,
                    )
            except Exception as exc:
                LOG.warning("Local supervision loop error: %s", type(exc).__name__)
            await asyncio.sleep(2.0)
    finally:
        upload_task.cancel()
        try:
            await upload_task
        except asyncio.CancelledError:
            pass
        await asyncio.to_thread(_stop_owned_local_runs, rt)
