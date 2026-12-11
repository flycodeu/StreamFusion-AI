import http.client
import logging

from app.platform.task_sync.assignments import receive_assignment
from app.platform.task_sync.models import Assignment, Inventory
from app.platform.task_sync.reconciler import reconcile_runs, reconcile_stops
from app.platform.transport.client import PlatformClient, RejectedRequest
from app.supervision.runtime_client import RuntimeClient
from app.tasks.inbox.repository import TaskInbox
from app.tasks.runs.repository import RunRepository

LOG = logging.getLogger("streamfusion.task_sync")


def _inventory(client: PlatformClient) -> tuple[list[Assignment], int]:
    after, version = 0, 0
    items: list[Assignment] = []
    revision: int | None = None
    while True:
        raw = client.request(
            "/nodes/sync",
            {
                "instanceId": client.instance,
                "afterId": after,
                "afterVersion": version,
            },
        )
        page = Inventory.model_validate_json(raw)
        if revision is not None and revision != page.assignmentRevision:
            raise ValueError("assignment revision changed during inventory scan")
        revision = page.assignmentRevision
        items.extend(page.assignments)
        if not page.hasMore:
            return items, page.assignmentRevision
        if not page.assignments:
            raise ValueError("empty continuation page")
        last = page.assignments[-1]
        cursor = int(last.assignmentId), last.taskVersion
        if cursor <= (after, version):
            raise ValueError("inventory cursor did not advance")
        after, version = cursor


def sync_assignments(
    client: PlatformClient,
    inbox: TaskInbox,
    runs: RunRepository,
    runtime: RuntimeClient,
    scenarios: dict[str, str],
    windows_expiry: dict[str, str | None],
) -> tuple[int, bool]:
    items, revision = _inventory(client)
    stops = reconcile_stops(client, inbox, runs, runtime, items)
    accepted_leases: dict[tuple[str, int], str] = {}
    for item in items:
        if item.desiredState == "STOPPED" and (
            (item.assignmentId, item.taskVersion) in stops.handled_keys
            or item.runId is not None
            or runs.get(item.assignmentId, item.taskVersion) is not None
        ):
            continue
        try:
            deadline = receive_assignment(client, inbox, item, scenarios=scenarios, runs=runs)
            if deadline:
                accepted_leases[(item.assignmentId, item.taskVersion)] = deadline
        except RejectedRequest as exc:
            if exc.status in (401, 403):
                raise
            if exc.status not in (404, 409):
                LOG.warning(
                    "Assignment receive failed assignmentId=%s status=%d",
                    item.assignmentId,
                    exc.status,
                )
        except (OSError, http.client.HTTPException):
            LOG.warning("Assignment receive interrupted assignmentId=%s", item.assignmentId)
    outcome = reconcile_runs(
        client,
        inbox,
        runs,
        runtime,
        items,
        stopped_run_ids=stops.stopped_run_ids,
        windows_expiry=windows_expiry,
        accepted_leases=accepted_leases,
    )
    return revision, outcome.has_starting_workers
