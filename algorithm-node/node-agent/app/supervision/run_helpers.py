"""Shared Runtime-run coercion, selection, construction, and stop helpers."""

from __future__ import annotations

import logging
import re
from typing import TYPE_CHECKING, Any

from app.core.enums import ACTIVE_RUNTIME_STATES, ReasonCode, RunPhase, RunState
from app.core.time_utils import utc_now_iso
from app.supervision.runtime_client import RuntimeClient, RuntimeRejected, RuntimeUnavailable

if TYPE_CHECKING:
    from app.tasks.runs.repository import RunRecord

REASON_CODE_RE = re.compile(r"^[A-Z][A-Z0-9_]{0,63}$")


def safe_reason_code(raw: object, fallback: str = ReasonCode.WORKER_CRASHED.value) -> str:
    if isinstance(raw, str) and REASON_CODE_RE.fullmatch(raw):
        return raw
    return fallback


def safe_non_empty_str(value: object) -> str | None:
    return str(value) if isinstance(value, str) and value else None


def model_capacity_message(rejection: RuntimeRejected) -> str:
    # Retain only the model identifier and count from the local error.
    match = re.match(r"模型 [a-zA-Z0-9_.-]{1,64} 已满（[0-9]{1,5}/[0-9]{1,5}）", rejection.detail)
    summary = match.group(0) if match else "模型实例任务数已满"
    return f"{summary}，请释放名额或提高该模型上限后重新启动"


def make_run_record(
    *,
    assignment_id: str,
    version: int,
    task_id: str,
    epoch: int,
    sha256: str,
    instance: str,
    run_id: str,
    actual_state: RunState | str,
    phase: RunPhase | str,
    worker_pid: int | None = None,
    lease_until: str | None = None,
    last_renewed_at: float = 0.0,
    reason_code: ReasonCode | str | None = None,
    message: str | None = None,
    reported_running: bool = False,
    reported_terminal: bool = False,
) -> RunRecord:
    """Construct a RunRecord normalizing enum values and setting a current UTC timestamp."""
    from app.tasks.runs.repository import RunRecord

    return RunRecord(
        assignment_id=assignment_id,
        version=version,
        task_id=task_id,
        epoch=epoch,
        sha256=sha256,
        instance=instance,
        run_id=run_id,
        actual_state=str(actual_state),
        phase=str(phase),
        worker_pid=worker_pid,
        lease_until=lease_until,
        last_renewed_at=last_renewed_at,
        reason_code=str(reason_code) if reason_code is not None else None,
        message=message,
        reported_running=reported_running,
        reported_terminal=reported_terminal,
        updated_at=utc_now_iso(),
    )


def log_runtime_error(
    logger: logging.Logger,
    prefix: str,
    exc: RuntimeUnavailable,
    **ctx: object,
) -> None:
    detail = f" status={exc.status}" if isinstance(exc, RuntimeRejected) else ""
    parts = " ".join(f"{k}={v}" for k, v in ctx.items())
    logger.warning(
        "%s%s error=%s%s",
        prefix,
        (" " + parts) if parts else "",
        type(exc).__name__,
        detail,
    )


def prefer_live_run(
    current: dict[str, Any] | None,
    candidate: dict[str, Any],
) -> dict[str, Any]:
    """Select the freshest live run entry, prioritizing active non-terminal states."""
    if current is None:
        return candidate
    cur_active = str(current.get("actualState") or "") in ACTIVE_RUNTIME_STATES
    cand_active = str(candidate.get("actualState") or "") in ACTIVE_RUNTIME_STATES
    if cand_active != cur_active:
        return candidate if cand_active else current
    cur_ts = str(current.get("updatedAt") or "")
    cand_ts = str(candidate.get("updatedAt") or "")
    return candidate if cand_ts >= cur_ts else current


def stop_active_runs_for_assignment(
    runtime: RuntimeClient,
    assignment_id: str,
    *,
    active_states: frozenset[str] = ACTIVE_RUNTIME_STATES,
) -> list[str]:
    """Stop every active Runtime worker belonging to assignment_id; return stopped runIds."""
    stopped: list[str] = []
    for live in runtime.list_runs():
        if live.get("assignmentId") == assignment_id and live.get("actualState") in active_states:
            run_id = str(live["runId"])
            runtime.stop_run(run_id)
            stopped.append(run_id)
    return stopped
