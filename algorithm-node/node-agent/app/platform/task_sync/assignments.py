import hashlib
import logging
from collections.abc import Mapping

from app.platform.task_sync.models import Assignment, TaskSettings
from app.platform.transport.client import PlatformClient, ResponseTooLarge
from app.tasks.inbox.repository import TaskInbox

LOG = logging.getLogger("streamfusion.task_sync")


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


def receive_assignment(client: PlatformClient, inbox: TaskInbox, item: Assignment) -> None:
    if item.desiredState == "STOPPED":
        if item.runId is None:
            inbox.discard(item.assignmentId, item.taskVersion)
            client.report(item, "STOPPED")
        return  # A worker with an active run reports its own stop.
    if item.state not in {"PENDING_SYNC", "ACCEPTED"}:
        return

    stored = inbox.digest(item.assignmentId, item.taskVersion)
    reason: str | None = None
    if stored is None:
        try:
            raw = client.request(item.address + "/spec")
        except ResponseTooLarge:
            reason = "INVALID_SPEC"
        else:
            reason = _check_spec(raw, item, client.settings.scenarios)
            if reason is None:
                inbox.store(
                    item.assignmentId,
                    item.taskVersion,
                    item.taskId,
                    client.instance,
                    item.sha256,
                    raw,
                )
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
    else:
        # Replay the acknowledgement after a failed delivery without rewriting the local row.
        client.report(item, "ACCEPTED")
