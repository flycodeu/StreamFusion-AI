import hashlib
import logging
from collections.abc import Mapping
from typing import TypeGuard

from app.config.settings import Settings
from app.platform.task_sync.models import Assignment, TaskSettings
from app.platform.transport.client import PlatformClient, ResponseTooLarge
from app.resources.admission import extract_resources, max_single_gpu_free_vram_mib
from app.resources.instance import sampler
from app.tasks.capacity import admission_lock, node_limit, occupied_assignments
from app.tasks.history import HistoryConflict
from app.tasks.inbox.repository import TaskInbox
from app.tasks.runs.repository import RunRepository

LOG = logging.getLogger("streamfusion.task_sync")


def _is_int(value: object) -> TypeGuard[int]:
    return isinstance(value, int) and not isinstance(value, bool)


def _is_number(value: object) -> TypeGuard[int | float]:
    return isinstance(value, (int, float)) and not isinstance(value, bool)


def _check_spec(raw: bytes, item: Assignment, scenarios: Mapping[str, str]) -> str | None:
    if hashlib.sha256(raw).hexdigest() != item.sha256:
        return "INVALID_SPEC"
    try:
        spec = TaskSettings.model_validate_json(raw)
    except ValueError:
        return "INVALID_SPEC"
    if (spec.assignmentId, spec.taskId, spec.taskVersion, spec.assignmentEpoch) != (
        item.assignmentId,
        item.taskId,
        item.taskVersion,
        item.assignmentEpoch,
    ):
        return "INVALID_SPEC"
    for scene in spec.scenarios:
        supported = scenarios.get(scene.scenarioCode)
        if supported != scene.parameterRevision and not (
            supported == "standard-2" and scene.parameterRevision == "standard-1"
        ):
            return "UNSUPPORTED_SCENARIO"
    return None


def _check_capacity(
    settings: Settings, inbox: TaskInbox, assignment_id: str | None = None
) -> str | None:
    # In-place version updates of an already-admitted assignment must not self-reject on capacity.
    if assignment_id is not None and inbox.has_assignment(assignment_id):
        return None
    sample = sampler.latest_snapshot()
    # Use the latest static Runtime ceiling only. Reserved seats are more recent than the
    # snapshot, particularly while a local task is waiting for its start response.
    inference = sample.get("inference")
    runtime_max = inference.get("maxTasks") if isinstance(inference, dict) else None
    agent_max = getattr(settings, "max_tasks", None)
    max_tasks = node_limit(
        agent_max if _is_int(agent_max) else None, runtime_max if _is_int(runtime_max) else None
    )
    if max_tasks is not None and len(occupied_assignments()) >= max_tasks:
        return "CAPACITY_EXCEEDED"
    resources = extract_resources(sample)
    if not resources:
        return None
    min_free_vram = getattr(settings, "min_free_vram_mb", 0)
    gpu_count = resources.get("gpuCount") or 0
    if _is_int(min_free_vram) and min_free_vram > 0 and gpu_count > 0:
        best_free_vram = max_single_gpu_free_vram_mib(sample)
        if best_free_vram is not None and best_free_vram < min_free_vram:
            return "INSUFFICIENT_VRAM"
    min_free_mem = getattr(settings, "min_free_mem_mb", 0)
    mem_total = resources.get("memoryTotalMiB")
    mem_used = resources.get("memoryUsedMiB")
    if (
        _is_int(min_free_mem)
        and min_free_mem > 0
        and _is_int(mem_total)
        and _is_int(mem_used)
        and max(0, mem_total - mem_used) < min_free_mem
    ):
        return "CAPACITY_EXCEEDED"
    max_cpu = getattr(settings, "max_cpu_percent", None)
    cpu_pct = resources.get("cpuPercent")
    if _is_number(max_cpu) and _is_number(cpu_pct) and float(cpu_pct) >= float(max_cpu):
        return "CAPACITY_EXCEEDED"
    return None


def receive_assignment(
    client: PlatformClient,
    inbox: TaskInbox,
    item: Assignment,
    *,
    scenarios: Mapping[str, str] | None = None,
    runs: RunRepository | None = None,
) -> str | None:
    if inbox.history and not inbox.history.matches(
        item.assignmentId, item.taskVersion, item.taskId, item.assignmentEpoch, item.sha256
    ):
        LOG.warning("Conflicting assignment task=%s assignment=%s", item.taskId, item.assignmentId)
        if item.desiredState != "STOPPED" and item.state in {"PENDING_SYNC", "ACCEPTED"}:
            client.report(
                item, "FAILED" if item.state == "ACCEPTED" else "REJECTED", "INVALID_SPEC"
            )
        return None
    if item.desiredState == "STOPPED":
        has_local_run = (
            runs is not None and runs.get(item.assignmentId, item.taskVersion) is not None
        )
        if item.runId is None and not has_local_run:
            inbox.discard(item.assignmentId, item.taskVersion)
            client.report(item, "STOPPED")
        return None
    if item.state not in {"PENDING_SYNC", "ACCEPTED"}:
        return None

    stored = inbox.digest(item.assignmentId, item.taskVersion)
    reason: str | None = None
    if stored is None:
        try:
            raw = client.request(item.address + "/spec")
        except ResponseTooLarge:
            reason = "INVALID_SPEC"
        else:
            effective_scenarios = client.settings.scenarios if scenarios is None else scenarios
            reason = _check_spec(raw, item, effective_scenarios)
            if reason is None:
                with admission_lock:
                    reason = _check_capacity(client.settings, inbox, item.assignmentId)
                    if reason is None:
                        try:
                            inbox.store(
                                item.assignmentId,
                                item.taskVersion,
                                item.taskId,
                                client.instance,
                                item.sha256,
                                raw,
                            )
                        except HistoryConflict:
                            reason = "INVALID_SPEC"
    elif stored != item.sha256:
        reason = "INVALID_SPEC"

    if reason:
        LOG.warning(
            "Task admission failed task=%s assignment=%s reason=%s",
            item.taskId,
            item.assignmentId,
            reason,
        )
        client.report(item, "FAILED" if item.state == "ACCEPTED" else "REJECTED", reason)
        return None
    receipt = client.report(item, "ACCEPTED")
    deadline = receipt.get("leaseExpiresAt")
    return deadline if isinstance(deadline, str) else None
