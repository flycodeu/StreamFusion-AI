from app.platform.task_sync.models import Assignment, Inventory
from app.platform.task_sync.reconciler import StartCursor, reconcile_runs, reconcile_stops
from app.platform.transport.client import PlatformClient
from app.supervision.runtime_client import RuntimeClient
from app.tasks.inbox.repository import TaskInbox
from app.tasks.runs.repository import RunRepository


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
    start_cursor: StartCursor | None = None,
) -> tuple[int, bool]:
    items, revision = _inventory(client)
    stops = reconcile_stops(client, inbox, runs, runtime, items)
    outcome = reconcile_runs(
        client,
        inbox,
        runs,
        runtime,
        items,
        stopped_run_ids=stops.stopped_run_ids,
        windows_expiry=windows_expiry,
        scenarios=scenarios,
        start_cursor=start_cursor,
    )
    return revision, outcome.has_starting_workers
