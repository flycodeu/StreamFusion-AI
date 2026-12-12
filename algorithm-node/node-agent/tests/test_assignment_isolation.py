"""Exercise the full sync round with a real test inbox and simulated transport faults."""

import hashlib
import json
from dataclasses import replace
from datetime import UTC, datetime, timedelta
from pathlib import Path
from unittest.mock import Mock, call
from uuid import uuid4

import pytest

from app.platform.task_sync.exchange import sync_assignments
from app.platform.task_sync.models import Assignment
from app.platform.task_sync.reconciler import StartCursor
from app.platform.transport.client import PlatformClient, RejectedRequest
from app.supervision.runtime_client import RuntimeClient, RuntimeUnavailable
from app.tasks.inbox.repository import TaskInbox
from app.tasks.runs.repository import RunRepository
from tests.test_run_reconciler import _settings

pytestmark = pytest.mark.django_db
EXAMPLE = Path(__file__).resolve().parents[3] / "contracts/examples/task-spec-v2.2.example.json"


class Round:
    def __init__(self, root: Path) -> None:
        self.client = Mock(spec=PlatformClient)
        self.client.settings = _settings(root)
        self.client.instance = str(uuid4())
        self.runtime = Mock(spec=RuntimeClient)
        self.runtime.list_runs.return_value = []
        self.inbox = TaskInbox()
        self.runs = RunRepository()
        self.items: list[Assignment] = []
        self.cursor = StartCursor()
        self.windows: dict[str, str | None] = {}
        self.until = (datetime.now(UTC) + timedelta(seconds=45)).isoformat()
        self.client.report.return_value = {"leaseExpiresAt": self.until}
        self.client.fetch_windows.return_value = (self.until, [])

    def add(self, aid: str, state: str = "RUNNING", version: int = 1) -> Assignment:
        spec = json.loads(EXAMPLE.read_bytes())
        spec.update(assignmentId=aid, taskId=f"1{aid}", taskVersion=version)
        raw = json.dumps(spec).encode()
        run_id = str(uuid4()) if state in {"RUNNING", "REVOKING"} else None
        item = Assignment.model_validate(
            {
                **spec,
                "desiredState": "STOPPED" if state == "REVOKING" else "RUNNING",
                "state": state,
                "runId": run_id,
                "sha256": hashlib.sha256(raw).hexdigest(),
            }
        )
        self.items.append(item)
        self.inbox.store(aid, version, item.taskId, self.client.instance, item.sha256, raw)
        if run_id:
            self.runtime.list_runs.return_value.append(
                {
                    "runId": run_id,
                    "agentInstanceId": self.client.instance,
                    "assignmentId": aid,
                    "taskVersion": version,
                    "actualState": "RUNNING",
                    "phase": "OBSERVING",
                }
            )
        return item

    def sync(self) -> tuple[int, bool]:
        self.client.request.return_value = json.dumps(
            {
                "schemaVersion": "1.1",
                "assignmentRevision": 7,
                "assignments": [item.model_dump() for item in self.items],
                "hasMore": False,
            }
        ).encode()
        return sync_assignments(
            self.client,
            self.inbox,
            self.runs,
            self.runtime,
            self.client.settings.scenarios,
            self.windows,
            self.cursor,
        )


@pytest.mark.parametrize("fault", [RejectedRequest(500), TimeoutError(), RejectedRequest(409)])
@pytest.mark.parametrize("reverse", [False, True])
def test_renewal_precedes_new_stream_and_survives_failure(
    tmp_path: Path, fault: Exception, reverse: bool
) -> None:
    batch = Round(tmp_path)
    start = batch.add("101", "ACCEPTED")
    live = batch.add("102")
    if reverse:
        batch.items.reverse()
    batch.client.fetch_stream.side_effect = fault
    batch.sync()
    assert batch.client.report.call_args_list == [
        call(live, "RUNNING", run_id=live.runId),
        call(start, "ACCEPTED"),
    ]
    batch.client.fetch_stream.assert_called_once_with(start)
    batch.runtime.renew_lease.assert_called_once_with(live.runId, batch.until)
    batch.runtime.start_run.assert_not_called()
    batch.runtime.stop_run.assert_not_called()


@pytest.mark.parametrize("operation", ["report", "fetch_windows"])
def test_failed_active_request_keeps_worker_but_still_cleans_real_orphan(
    tmp_path: Path, operation: str
) -> None:
    batch = Round(tmp_path)
    first = batch.add("101")
    other = batch.add("102")
    orphan = batch.add("103")
    batch.items.pop()
    endpoint = getattr(batch.client, operation)
    endpoint.side_effect = [TimeoutError(), endpoint.return_value]
    batch.sync()
    batch.runtime.renew_lease.assert_any_call(other.runId, batch.until)
    batch.runtime.stop_run.assert_called_once_with(orphan.runId)
    assert batch.inbox.digest("101", 1) == first.sha256
    if operation == "fetch_windows":
        assert batch.runs.get("101", 1).lease_until == batch.until


def test_failed_stop_receipt_does_not_block_other_renewals(tmp_path: Path) -> None:
    batch = Round(tmp_path)
    stopped = batch.add("101", "REVOKING")
    other = batch.add("102")
    batch.client.report.side_effect = [RejectedRequest(502), batch.client.report.return_value]
    batch.sync()
    batch.runtime.stop_run.assert_called_once_with(stopped.runId)
    batch.runtime.renew_lease.assert_called_once_with(other.runId, batch.until)
    assert batch.inbox.digest("101", 1) == stopped.sha256


def test_running_workers_renew_in_lease_deadline_order(tmp_path: Path) -> None:
    batch = Round(tmp_path)
    later = batch.add("101")
    sooner = batch.add("102")
    batch.sync()
    for item, seconds in ((later, 25), (sooner, 10)):
        record = batch.runs.get(item.assignmentId, item.taskVersion)
        assert record is not None
        deadline = (datetime.now(UTC) + timedelta(seconds=seconds)).isoformat()
        batch.runs.upsert(replace(record, lease_until=deadline, last_renewed_at=0))
    batch.client.report.reset_mock()
    batch.sync()
    assert [c.args[0] for c in batch.client.report.call_args_list] == [sooner, later]


def test_failed_upgrade_protects_older_run(tmp_path: Path) -> None:
    batch = Round(tmp_path)
    previous = batch.add("101")
    batch.items.clear()
    batch.add("101", "ACCEPTED", version=2)
    batch.client.fetch_stream.side_effect = RejectedRequest(503)
    batch.sync()
    batch.runtime.stop_run.assert_not_called()
    assert batch.inbox.digest("101", 1) == previous.sha256


def test_conflict_only_stops_matching_worker(tmp_path: Path) -> None:
    batch = Round(tmp_path)
    revoked = batch.add("101")
    other = batch.add("102")
    batch.client.report.side_effect = [RejectedRequest(409), batch.client.report.return_value]
    batch.sync()
    batch.runtime.stop_run.assert_called_once_with(revoked.runId)
    batch.runtime.renew_lease.assert_called_once_with(other.runId, batch.until)


@pytest.mark.parametrize("status", [401, 403])
def test_identity_failure_reaches_node_coordinator(tmp_path: Path, status: int) -> None:
    batch = Round(tmp_path)
    batch.add("101")
    batch.client.report.side_effect = RejectedRequest(status)
    with pytest.raises(RejectedRequest) as caught:
        batch.sync()
    assert caught.value.status == status


def test_stream_forbidden_is_a_single_task_failure(tmp_path: Path) -> None:
    batch = Round(tmp_path)
    denied = batch.add("101", "ACCEPTED")
    other = batch.add("102")
    batch.client.fetch_stream.side_effect = RejectedRequest(403)
    batch.sync()
    batch.client.report.assert_any_call(denied, "FAILED", "STREAM_FORBIDDEN", run_id=None)
    batch.runtime.renew_lease.assert_called_once_with(other.runId, batch.until)
    batch.runtime.stop_run.assert_not_called()


@pytest.mark.parametrize("fault", [TimeoutError(), RejectedRequest(500), RejectedRequest(409)])
def test_slow_starts_rotate_without_starving_renewals(
    tmp_path: Path, monkeypatch: pytest.MonkeyPatch, fault: Exception
) -> None:
    clock = [100.0]
    monkeypatch.setattr("app.platform.task_sync.reconciler.monotonic", lambda: clock[0])
    batch = Round(tmp_path)
    starts = [batch.add(str(aid), "ACCEPTED") for aid in (101, 102, 103)]
    healthy = batch.add("104")

    def slow_stream(item: Assignment) -> str:
        clock[0] += 12
        raise fault

    base = datetime.now(UTC)

    def grant(item: Assignment, state: str, **kwargs: object) -> dict[str, str]:
        return {"leaseExpiresAt": (base + timedelta(seconds=clock[0] - 100 + 45)).isoformat()}

    batch.client.fetch_stream.side_effect = slow_stream
    batch.client.report.side_effect = grant
    for _ in range(9):
        assert batch.sync() == (7, True)
    assert batch.client.fetch_stream.call_args_list == [call(item) for item in starts] * 3
    assert [c.args[0] for c in batch.runtime.renew_lease.call_args_list] == [healthy.runId] * 9
    batch.runtime.stop_run.assert_not_called()


def test_conflict_with_failed_stop_never_refreshes_revoked_windows(tmp_path: Path) -> None:
    batch = Round(tmp_path)
    revoked = batch.add("101")
    batch.runtime.stop_run.side_effect = RuntimeUnavailable()
    batch.client.report.side_effect = RejectedRequest(409)
    batch.sync()
    batch.runtime.stop_run.assert_called_once_with(revoked.runId)
    batch.client.fetch_windows.assert_not_called()
    assert batch.inbox.digest("101", 1) == revoked.sha256


def test_stream_authentication_failure_reaches_node_coordinator(tmp_path: Path) -> None:
    batch = Round(tmp_path)
    batch.add("101", "ACCEPTED")
    batch.client.fetch_stream.side_effect = RejectedRequest(401)
    with pytest.raises(RejectedRequest) as caught:
        batch.sync()
    assert caught.value.status == 401
    batch.runtime.start_run.assert_not_called()


def test_stop_without_local_or_platform_run_reports_once(tmp_path: Path) -> None:
    batch = Round(tmp_path)
    item = batch.add("101", "ACCEPTED").model_copy(
        update={"desiredState": "STOPPED", "state": "REVOKING"}
    )
    batch.items = [item]
    batch.sync()
    batch.client.report.assert_called_once_with(item, "STOPPED")
    assert batch.inbox.list_keys() == []
