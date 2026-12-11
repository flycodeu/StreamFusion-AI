from __future__ import annotations

import asyncio
import hashlib
import json
from datetime import UTC, datetime, timedelta
from pathlib import Path
from unittest.mock import Mock
from uuid import uuid4

import pytest

from app.config.settings import Settings
from app.nodes import runtime as runtime_mod
from app.platform.task_sync.assignments import receive_assignment
from app.platform.task_sync.models import Assignment
from app.platform.task_sync.reconciler import reconcile_runs, reconcile_stops
from app.platform.task_sync.service import _sync_loop
from app.platform.transport.client import PlatformClient, RejectedRequest
from app.supervision.runtime_client import RuntimeClient, RuntimeRejected, RuntimeUnavailable
from app.tasks.inbox.repository import TaskInbox
from app.tasks.runs.repository import RunRecord, RunRepository

EXAMPLE = (
    Path(__file__).resolve().parents[3] / "contracts" / "examples" / "task-spec-v2.1.example.json"
)


def _settings(tmp_path: Path, **extra: object) -> Settings:
    return Settings(
        _env_file=None,
        work_dir=tmp_path,
        platform_url="http://127.0.0.1:8070",
        node_id="edge-01",
        platform_token="x" * 32,
        scenarios={"helmet_missing": "standard-2"},
        lease_renew_interval_seconds=10,
        **extra,
    )


def _item_and_raw(
    *, version: int = 1, assignment_id: str | None = None
) -> tuple[Assignment, bytes]:
    raw = EXAMPLE.read_bytes()
    spec = json.loads(raw)
    if assignment_id is not None:
        spec["assignmentId"] = assignment_id
    spec["taskVersion"] = version
    encoded = json.dumps(spec, ensure_ascii=False).encode("utf-8")
    item = Assignment.model_validate(
        {
            **spec,
            "state": "ACCEPTED",
            "desiredState": "RUNNING",
            "sha256": hashlib.sha256(encoded).hexdigest(),
        }
    )
    return item, encoded


def _grant(item: Assignment) -> dict[tuple[str, int], str]:
    deadline = (datetime.now(UTC) + timedelta(seconds=45)).isoformat()
    return {(item.assignmentId, item.taskVersion): deadline}


def test_platform_client_parses_stream_url_and_lease_expires_at(
    tmp_path: Path, monkeypatch
) -> None:
    item, _raw = _item_and_raw()
    client = PlatformClient(_settings(tmp_path))

    def fake_send(_conn, _lock, path: str, _body=None) -> bytes:
        if path.endswith("/stream"):
            return json.dumps(
                {"code": "SUCCESS", "data": {"url": "rtsp://cam.local/live"}}
            ).encode()
        if path.endswith("/windows"):
            return json.dumps(
                {
                    "code": "SUCCESS",
                    "data": {
                        "validUntil": "2026-12-06T12:00:45Z",
                        "windows": [
                            {"start": "2026-12-06T12:00:00Z", "end": "2026-12-06T12:00:45Z"}
                        ],
                    },
                }
            ).encode()
        if path.endswith("/receipts"):
            return json.dumps(
                {
                    "code": "SUCCESS",
                    "data": {"state": "RUNNING", "leaseExpiresAt": "2026-12-06T12:00:45Z"},
                }
            ).encode()
        raise AssertionError(f"unexpected path {path}")

    monkeypatch.setattr(client, "_send", fake_send)
    assert client.fetch_stream(item) == "rtsp://cam.local/live"
    valid_until, windows = client.fetch_windows(item)
    assert valid_until == "2026-12-06T12:00:45Z"
    assert windows == [{"start": "2026-12-06T12:00:00Z", "end": "2026-12-06T12:00:45Z"}]
    receipt = client.report(item, "RUNNING", run_id=str(uuid4()))
    assert receipt["leaseExpiresAt"] == "2026-12-06T12:00:45Z"


@pytest.mark.django_db
def test_reconciler_full_lifecycle_lease_renewal_and_window_refresh(
    tmp_path: Path, monkeypatch
) -> None:
    item, raw = _item_and_raw()
    inbox = TaskInbox()
    runs = RunRepository()
    instance = str(uuid4())
    inbox.initialize(instance)
    runs.initialize(instance)
    inbox.store(item.assignmentId, item.taskVersion, item.taskId, instance, item.sha256, raw)

    secret_rtsp = "rtsp://admin:never_persist_pw_999@192.168.10.20/stream1"
    expiring_soon = (datetime.now(UTC) + timedelta(seconds=5)).isoformat().replace("+00:00", "Z")
    refreshed_end = (datetime.now(UTC) + timedelta(minutes=5)).isoformat().replace("+00:00", "Z")
    client = Mock(spec=PlatformClient)
    client.instance = instance
    client.settings = _settings(tmp_path)
    client.fetch_stream.return_value = secret_rtsp
    client.fetch_windows.side_effect = [
        (expiring_soon, [{"start": "2026-12-06T00:00:00Z", "end": expiring_soon}]),
        (refreshed_end, [{"start": "2026-12-06T00:00:00Z", "end": refreshed_end}]),
    ]
    client.report.return_value = {"state": "RUNNING", "leaseExpiresAt": "2026-12-06T12:00:45Z"}

    started_payloads: list[dict[str, object]] = []
    runtime = Mock(spec=RuntimeClient)
    runtime.list_runs.return_value = []

    def fake_start(payload: dict[str, object]) -> dict[str, object]:
        started_payloads.append(payload)
        return {
            "runId": payload["runId"],
            "agentInstanceId": instance,
            "actualState": "CONNECTING",
            "phase": "CONNECTING_SOURCE",
            "pid": 43210,
        }

    runtime.start_run.side_effect = fake_start

    clock_now = [100.0]
    monkeypatch.setattr("app.platform.task_sync.reconciler.monotonic", lambda: clock_now[0])
    windows_expiry: dict[str, str | None] = {}

    # Cycle 1: launches worker with ephemeral streamUrl + windows; sets has_starting_workers.
    reconcile_runs(client, inbox, runs, runtime, [item])
    runtime.start_run.assert_not_called()
    grants = _grant(item)
    outcome = reconcile_runs(
        client, inbox, runs, runtime, [item], windows_expiry=windows_expiry, accepted_leases=grants
    )
    assert outcome.has_starting_workers is True
    assert len(started_payloads) == 1
    run_id = str(started_payloads[0]["runId"])
    assert started_payloads[0]["streamUrl"] == secret_rtsp
    assert started_payloads[0]["leaseExpiresAt"] == grants[(item.assignmentId, item.taskVersion)]
    assert len(started_payloads[0]["windows"]) == 1  # type: ignore[arg-type]
    client.report.assert_not_called()

    # Secret RTSP URL was NEVER persisted in DB models or exposed in list_configs().
    from app.tasks.models import TaskConfig, TaskHistoryRecord, TaskRun

    for model in (TaskConfig, TaskRun, TaskHistoryRecord):
        assert "never_persist_pw_999" not in repr(list(model.objects.values()))
    listed = inbox.list_configs("+08:00")
    assert len(listed) == 1
    assert listed[0]["actualState"] == "CONNECTING"
    assert listed[0]["workerPid"] == 43210
    assert listed[0]["runId"] == run_id
    assert "never_persist_pw_999" not in json.dumps(listed)

    # Cycle 2: worker reaches RUNNING -> sends RUNNING receipt & pushes refreshed windows.
    runtime.list_runs.return_value = [
        {
            "runId": run_id,
            "agentInstanceId": instance,
            "assignmentId": item.assignmentId,
            "taskVersion": item.taskVersion,
            "actualState": "RUNNING",
            "phase": "OBSERVING",
            "pid": 43210,
            "firstObservedAt": "2026-12-06T12:00:01Z",
        }
    ]
    outcome = reconcile_runs(client, inbox, runs, runtime, [item], windows_expiry=windows_expiry)
    assert outcome.has_starting_workers is False
    client.report.assert_called_once_with(
        item, "RUNNING", run_id=run_id, observed_at="2026-12-06T12:00:01Z"
    )
    runtime.renew_lease.assert_called_once_with(run_id, "2026-12-06T12:00:45Z")
    runtime.update_windows.assert_called_once_with(
        run_id, [{"start": "2026-12-06T00:00:00Z", "end": refreshed_end}]
    )
    listed = inbox.list_configs("+08:00")
    assert listed[0]["actualState"] == "RUNNING"
    assert listed[0]["leaseUntil"] == "2026-12-06 20:00:45"

    # Cycle 3: before lease_renew_interval_seconds (10s), RUNNING item is not renewed again.
    client.report.reset_mock()
    running_item = item.model_copy(update={"state": "RUNNING", "runId": run_id})
    clock_now[0] = 105.0
    reconcile_runs(client, inbox, runs, runtime, [running_item], windows_expiry=windows_expiry)
    client.report.assert_not_called()

    # Cycle 4: after >= 10s, Agent renews lease (< 45s TTL).
    clock_now[0] = 111.0
    reconcile_runs(client, inbox, runs, runtime, [running_item], windows_expiry=windows_expiry)
    client.report.assert_called_once_with(running_item, "RUNNING", run_id=run_id)

    # Cycle 5: Platform revokes assignment -> stop worker FIRST then report STOPPED.
    client.report.reset_mock()
    revoking = running_item.model_copy(update={"desiredState": "STOPPED", "state": "REVOKING"})
    stop_outcome = reconcile_stops(client, inbox, runs, runtime, [revoking])
    assert stop_outcome.stopped_run_ids == {run_id}
    assert stop_outcome.handled_keys == {(item.assignmentId, item.taskVersion)}
    runtime.stop_run.assert_called_once_with(run_id)
    client.report.assert_called_once_with(revoking, "STOPPED", run_id=run_id)
    reconcile_runs(
        client,
        inbox,
        runs,
        runtime,
        [revoking],
        stopped_run_ids=stop_outcome.stopped_run_ids,
    )
    assert runs.get(item.assignmentId, item.taskVersion) is None
    assert inbox.count_configs() == 0


@pytest.mark.django_db
def test_stop_before_first_running_receipt_stops_local_worker_first(tmp_path: Path) -> None:
    item, raw = _item_and_raw()
    inbox = TaskInbox()
    runs = RunRepository()
    instance = str(uuid4())
    inbox.initialize(instance)
    runs.initialize(instance)
    inbox.store(item.assignmentId, item.taskVersion, item.taskId, instance, item.sha256, raw)
    local_run_id = str(uuid4())
    runs.upsert(
        RunRecord(
            assignment_id=item.assignmentId,
            version=item.taskVersion,
            task_id=item.taskId,
            epoch=item.assignmentEpoch,
            sha256=item.sha256,
            instance=instance,
            run_id=local_run_id,
            actual_state="CONNECTING",
            phase="CONNECTING_SOURCE",
            worker_pid=5555,
            lease_until=None,
            last_renewed_at=0.0,
            reason_code=None,
            message=None,
            reported_running=False,
            reported_terminal=False,
            updated_at="2026-12-06T00:00:00Z",
        )
    )

    client = Mock(spec=PlatformClient)
    client.instance = instance
    client.settings = _settings(tmp_path)
    runtime = Mock(spec=RuntimeClient)

    # Platform revokes BEFORE reported_running, so item.runId is None!
    revoking = item.model_copy(
        update={"desiredState": "STOPPED", "state": "REVOKING", "runId": None}
    )

    # If runtime is unavailable, receive_assignment & reconcile_stops MUST NOT confirm STOPPED.
    runtime.stop_run.side_effect = RuntimeUnavailable("down")
    receive_assignment(client, inbox, revoking, runs=runs)
    stop_outcome = reconcile_stops(client, inbox, runs, runtime, [revoking])
    assert stop_outcome.stopped_run_ids == set()
    client.report.assert_not_called()
    assert runs.get(item.assignmentId, item.taskVersion) is not None

    # Once runtime responds, local worker is stopped BEFORE reporting STOPPED(run_id=None).
    runtime.stop_run.side_effect = None
    runtime.stop_run.return_value = {"runId": local_run_id, "actualState": "STOPPED"}
    stop_outcome = reconcile_stops(client, inbox, runs, runtime, [revoking])
    assert stop_outcome.stopped_run_ids == {local_run_id}
    assert stop_outcome.handled_keys == {(item.assignmentId, item.taskVersion)}
    runtime.stop_run.assert_called_with(local_run_id)
    client.report.assert_called_once_with(revoking, "STOPPED", run_id=None)
    assert runs.get(item.assignmentId, item.taskVersion) is None
    assert inbox.count_configs() == 0


@pytest.mark.django_db
def test_inplace_upgrade_make_before_break_and_pruning(tmp_path: Path) -> None:
    item_v1, raw_v1 = _item_and_raw(version=1)
    item_v2, raw_v2 = _item_and_raw(version=2)
    inbox = TaskInbox()
    runs = RunRepository()
    instance = str(uuid4())
    inbox.initialize(instance)
    runs.initialize(instance)
    inbox.store(item_v1.assignmentId, 1, item_v1.taskId, instance, item_v1.sha256, raw_v1)
    inbox.store(item_v2.assignmentId, 2, item_v2.taskId, instance, item_v2.sha256, raw_v2)

    run_v1 = str(uuid4())
    run_v2 = str(uuid4())
    client = Mock(spec=PlatformClient)
    client.instance = instance
    client.settings = _settings(tmp_path)
    client.fetch_windows.return_value = (None, [])
    client.fetch_stream.return_value = "rtsp://cam.local/v2"
    client.report.return_value = {"state": "RUNNING", "leaseExpiresAt": "2026-12-06T12:00:45Z"}

    runtime = Mock(spec=RuntimeClient)
    runtime.list_runs.return_value = [
        {
            "runId": run_v1,
            "agentInstanceId": instance,
            "assignmentId": item_v1.assignmentId,
            "taskVersion": 1,
            "actualState": "RUNNING",
            "phase": "OBSERVING",
            "pid": 1111,
        }
    ]
    runtime.start_run.return_value = {
        "runId": run_v2,
        "agentInstanceId": instance,
        "actualState": "CONNECTING",
        "phase": "CONNECTING_SOURCE",
        "pid": 2222,
    }

    # Inventory only contains v2! While v2 is CONNECTING, v1 MUST stay protected (not killed).
    reconcile_runs(client, inbox, runs, runtime, [item_v2], accepted_leases=_grant(item_v2))
    runtime.stop_run.assert_not_called()
    assert set(inbox.list_keys()) == {(item_v1.assignmentId, 1), (item_v2.assignmentId, 2)}

    # Once v2 reaches RUNNING and reports to Platform, v1 is stopped and discarded cleanly.
    v2_started_id = str(runtime.start_run.call_args.args[0]["runId"])
    runtime.list_runs.return_value = [
        {
            "runId": run_v1,
            "agentInstanceId": instance,
            "assignmentId": item_v1.assignmentId,
            "taskVersion": 1,
            "actualState": "RUNNING",
            "phase": "OBSERVING",
            "pid": 1111,
        },
        {
            "runId": v2_started_id,
            "agentInstanceId": instance,
            "assignmentId": item_v2.assignmentId,
            "taskVersion": 2,
            "actualState": "DEGRADED",
            "phase": "INFERENCE_ERROR",
            "pid": 2222,
        },
    ]
    reconcile_runs(client, inbox, runs, runtime, [item_v2])
    client.report.assert_not_called()
    runtime.stop_run.assert_not_called()

    runtime.list_runs.return_value[-1].update(
        actualState="RUNNING", phase="OBSERVING", firstObservedAt="2026-12-06T12:00:01Z"
    )
    reconcile_runs(client, inbox, runs, runtime, [item_v2])
    client.report.assert_called_once_with(
        item_v2, "RUNNING", run_id=v2_started_id, observed_at="2026-12-06T12:00:01Z"
    )
    runtime.stop_run.assert_called_once_with(run_v1)
    assert inbox.list_keys() == [(item_v2.assignmentId, 2)]

    # If v2 disappears from inventory (e.g. FAILED and reassigned), inbox is pruned to count 0.
    runtime.list_runs.return_value = []
    reconcile_runs(client, inbox, runs, runtime, [])
    assert inbox.count_configs() == 0
    assert runs.get(item_v2.assignmentId, 2) is None


@pytest.mark.django_db
def test_reconciler_handles_stopped_loop_404_windows_503_capacity_and_409_lease(
    tmp_path: Path,
) -> None:
    item, raw = _item_and_raw()
    inbox = TaskInbox()
    runs = RunRepository()
    instance = str(uuid4())
    inbox.initialize(instance)
    runs.initialize(instance)
    inbox.store(item.assignmentId, item.taskVersion, item.taskId, instance, item.sha256, raw)

    client = Mock(spec=PlatformClient)
    client.instance = instance
    client.settings = _settings(tmp_path)
    runtime = Mock(spec=RuntimeClient)

    # 1. GET /windows returning 404 skips starting worker rather than fabricating windows=[].
    runtime.list_runs.return_value = []
    client.fetch_windows.side_effect = RejectedRequest(404)
    reconcile_runs(client, inbox, runs, runtime, [item], accepted_leases=_grant(item))
    runtime.start_run.assert_not_called()

    # 2. RuntimeRejected(503) persists RunRecord(FAILED/CAPACITY_EXCEEDED) & reports to Platform.
    client.fetch_windows.side_effect = None
    client.fetch_windows.return_value = (None, [])
    client.fetch_stream.return_value = "rtsp://cam.local/live"
    runtime.start_run.side_effect = RuntimeRejected(503)
    reconcile_runs(client, inbox, runs, runtime, [item], accepted_leases=_grant(item))
    client.report.assert_called_once_with(item, "FAILED", "CAPACITY_EXCEEDED", run_id=None)
    failed_rec = runs.get(item.assignmentId, item.taskVersion)
    assert failed_rec is not None
    assert failed_rec.actual_state == "FAILED"
    assert failed_rec.reason_code == "CAPACITY_EXCEEDED"
    assert failed_rec.reported_terminal is True
    # Terminal FAILED assignments do not keep inflating max_tasks count.
    assert inbox.count_configs() == 0

    # 2b. Empty initial windows=[] with validUntil still populates expiry_cache for refresh.
    runs.delete(item.assignmentId, item.taskVersion)
    client.report.reset_mock()
    runtime.start_run.side_effect = None
    expiring_soon = (datetime.now(UTC) + timedelta(seconds=5)).isoformat().replace("+00:00", "Z")
    later_end = (datetime.now(UTC) + timedelta(minutes=5)).isoformat().replace("+00:00", "Z")
    client.fetch_windows.side_effect = [
        (expiring_soon, []),
        (later_end, [{"start": "2026-12-06T00:00:00Z", "end": later_end}]),
    ]
    client.report.return_value = {"state": "RUNNING", "leaseExpiresAt": later_end}
    empty_win_run_id = str(uuid4())
    runtime.start_run.return_value = {
        "runId": empty_win_run_id,
        "agentInstanceId": instance,
        "actualState": "CONNECTING",
        "phase": "CONNECTING_SOURCE",
        "pid": 1234,
    }
    expiry_map: dict[str, str | None] = {}
    reconcile_runs(
        client,
        inbox,
        runs,
        runtime,
        [item],
        windows_expiry=expiry_map,
        accepted_leases=_grant(item),
    )
    started_id = str(runtime.start_run.call_args.args[0]["runId"])
    assert expiry_map[started_id] == expiring_soon
    runtime.list_runs.return_value = [
        {
            "runId": started_id,
            "agentInstanceId": instance,
            "assignmentId": item.assignmentId,
            "taskVersion": item.taskVersion,
            "actualState": "RUNNING",
            "phase": "OBSERVING",
            "pid": 1234,
        }
    ]
    reconcile_runs(client, inbox, runs, runtime, [item], windows_expiry=expiry_map)
    runtime.update_windows.assert_called_once_with(
        started_id, [{"start": "2026-12-06T00:00:00Z", "end": later_end}]
    )
    runtime.update_windows.reset_mock()
    client.fetch_windows.side_effect = None
    client.fetch_windows.return_value = (None, [])

    # 3. Runtime reporting STOPPED for a platform-bound runId transitions to terminal FAILED once
    #    and never loops calling start_run again.
    client.report.reset_mock()
    runtime.start_run.reset_mock()
    runtime.start_run.side_effect = None
    runs.delete(item.assignmentId, item.taskVersion)
    bound_run_id = str(uuid4())
    running_item = item.model_copy(update={"state": "RUNNING", "runId": bound_run_id})
    runtime.list_runs.return_value = [
        {
            "runId": bound_run_id,
            "agentInstanceId": instance,
            "assignmentId": item.assignmentId,
            "taskVersion": item.taskVersion,
            "actualState": "STOPPED",
            "phase": "STOPPED",
        }
    ]
    reconcile_runs(client, inbox, runs, runtime, [running_item])
    runtime.start_run.assert_not_called()
    client.report.assert_called_once_with(
        running_item, "FAILED", "WORKER_CRASHED", run_id=bound_run_id
    )

    # 4. A source change revokes the grant during RUNNING renewal and stops the old worker.
    client.report.reset_mock()
    runtime.stop_run.reset_mock()
    runs.delete(item.assignmentId, item.taskVersion)
    live_run_id = str(uuid4())
    active_item = item.model_copy(update={"state": "RUNNING", "runId": live_run_id})
    runtime.list_runs.return_value = [
        {
            "runId": live_run_id,
            "agentInstanceId": instance,
            "assignmentId": item.assignmentId,
            "taskVersion": item.taskVersion,
            "actualState": "RUNNING",
            "phase": "OBSERVING",
            "pid": 9001,
        }
    ]
    client.report.return_value = {"state": "REVOKING", "leaseExpiresAt": None}
    reconcile_runs(client, inbox, runs, runtime, [active_item])
    runtime.stop_run.assert_called_once_with(live_run_id)
    assert runs.get(item.assignmentId, item.taskVersion) is None


@pytest.mark.django_db(transaction=True)
def test_discover_scenarios_cap_and_401_fences_runtime(tmp_path: Path, monkeypatch) -> None:
    settings = _settings(tmp_path)
    huge_revs = {f"scene_{i}": "standard-1" for i in range(300)}
    monkeypatch.setattr(
        runtime_mod,
        "_request",
        lambda _s, _p: json.dumps(
            {
                "mode": "worker",
                "models": [],
                "runningTasks": 0,
                "scenarioRevisions": {
                    "helmet_missing": "standard-1",
                    "INVALID!": "standard-1",
                    **huge_revs,
                },
            }
        ).encode("utf-8"),
    )
    merged, _ = runtime_mod.collect(settings)
    assert len(merged) == 256
    assert merged["helmet_missing"] == "standard-2"

    # Authority loss (401) in _sync_loop fences active workers on runtime.
    async def _run_until_fenced() -> None:
        client = Mock(spec=PlatformClient)
        client.instance = str(uuid4())
        client.settings = settings
        client.request.side_effect = RejectedRequest(401, "/nodes/sync")
        inbox = TaskInbox()
        runs = RunRepository()
        runtime = Mock(spec=RuntimeClient)

        runtime.list_runs.return_value = [
            {"agentInstanceId": client.instance, "runId": "owned"},
            {"agentInstanceId": "other", "runId": "keep"},
        ]
        sleep_calls = 0

        async def stop_after_one_error(_delay: float) -> None:
            nonlocal sleep_calls
            sleep_calls += 1
            if sleep_calls >= 1:
                raise asyncio.CancelledError

        monkeypatch.setattr("app.platform.task_sync.service.asyncio.sleep", stop_after_one_error)
        monkeypatch.setattr(
            "app.platform.task_sync.service.collect",
            lambda _s: ({"helmet_missing": "standard-2"}, {}),
        )
        with pytest.raises(asyncio.CancelledError):
            await _sync_loop(client, inbox, runs, runtime)
        runtime.fence.assert_called_once_with(client.instance, scope="PLATFORM")
        runtime.stop_run.assert_called_once_with("owned")

    asyncio.run(_run_until_fenced())


@pytest.mark.django_db(transaction=True)
def test_synchronize_calls_offline_and_logs_409_conflict_context(
    tmp_path: Path, monkeypatch, caplog
) -> None:
    import logging

    from app.platform.task_sync.service import synchronize
    from app.platform.task_sync.status import get_sync_status

    settings = _settings(tmp_path)
    created_clients: list[Mock] = []

    def make_client(_s: Settings) -> Mock:
        c = Mock(spec=PlatformClient)
        c.instance = str(uuid4())
        c.settings = settings
        c.register.side_effect = [None]
        c.request.side_effect = [asyncio.CancelledError]
        created_clients.append(c)
        return c

    monkeypatch.setattr("app.platform.task_sync.service.PlatformClient", make_client)
    monkeypatch.setattr(
        "app.platform.task_sync.service.RuntimeClient",
        lambda _s: Mock(spec=RuntimeClient, **{"list_runs.return_value": []}),
    )
    monkeypatch.setattr(
        "app.platform.task_sync.service.collect",
        lambda _s: ({"helmet_missing": "standard-2"}, {}),
    )

    with pytest.raises(asyncio.CancelledError):
        asyncio.run(synchronize(settings))
    created_clients[0].offline.assert_called_once()
    created_clients[0].close.assert_called_once()

    # Check 409 register conflict message and log formatting.
    async def _run_conflict() -> None:
        client = Mock(spec=PlatformClient)
        client.instance = str(uuid4())
        client.settings = settings
        client.register.side_effect = RejectedRequest(409, "/nodes/register", "CONFLICT")
        inbox = TaskInbox()
        runs = RunRepository()
        runtime = Mock(spec=RuntimeClient)

        async def stop_sleep(_delay: float) -> None:
            raise asyncio.CancelledError

        monkeypatch.setattr("app.platform.task_sync.service.asyncio.sleep", stop_sleep)
        with pytest.raises(asyncio.CancelledError):
            await _sync_loop(client, inbox, runs, runtime)

    with caplog.at_level(logging.WARNING, logger="streamfusion.task_sync"):
        asyncio.run(_run_conflict())
    assert "节点实例冲突" in str(get_sync_status()["lastError"])
    assert any("path=/nodes/register" in rec.getMessage() for rec in caplog.records)


@pytest.mark.django_db(transaction=True)
def test_synchronize_runs_event_delivery_independently_of_lease_sync(
    tmp_path: Path, monkeypatch
) -> None:
    import threading
    import time

    from app.platform.task_sync.service import synchronize

    settings = _settings(tmp_path).model_copy(update={"lease_renew_interval_seconds": 2})
    delivery_started = threading.Event()
    delivery_release = threading.Event()
    sync_iterations = 0

    def slow_events_step(_client, *, revision: int) -> None:
        if revision != 1:
            return
        delivery_started.set()
        delivery_release.wait(timeout=2.0)

    def make_client(_s: Settings) -> Mock:
        c = Mock(spec=PlatformClient)
        c.instance = str(uuid4())
        c.settings = settings
        c.register.return_value = None

        def request(path: str, _body: object = None) -> bytes:
            nonlocal sync_iterations
            if path == "/nodes/sync":
                sync_iterations += 1
                return json.dumps(
                    {
                        "schemaVersion": "1.1",
                        "assignmentRevision": sync_iterations,
                        "assignments": [],
                        "hasMore": False,
                    }
                ).encode()
            return b"{}"

        def watch(_rev: int, _timeout: int) -> None:
            assert sync_iterations < 60, "result delivery task did not start"
            if sync_iterations >= 2 and delivery_started.is_set():
                raise asyncio.CancelledError
            time.sleep(0.05)

        c.request.side_effect = request
        c.watch.side_effect = watch
        return c

    monkeypatch.setattr("app.platform.task_sync.service.PlatformClient", make_client)
    monkeypatch.setattr(
        "app.platform.task_sync.service.RuntimeClient",
        lambda _s: Mock(spec=RuntimeClient, **{"list_runs.return_value": []}),
    )
    monkeypatch.setattr(
        "app.platform.task_sync.service.collect",
        lambda _s: ({"helmet_missing": "standard-2"}, {}),
    )
    monkeypatch.setattr("app.platform.task_sync.service.process_pending_reports", slow_events_step)

    with pytest.raises(asyncio.CancelledError):
        asyncio.run(synchronize(settings))
    delivery_release.set()
    assert sync_iterations >= 2


@pytest.mark.django_db
def test_reconciler_persists_reported_running_even_when_runtime_renew_lease_fails_409(
    tmp_path: Path,
) -> None:
    item, raw = _item_and_raw()
    inbox = TaskInbox()
    runs = RunRepository()
    instance = str(uuid4())
    run_id = str(uuid4())
    inbox.initialize(instance)
    runs.initialize(instance)
    inbox.store(item.assignmentId, item.taskVersion, item.taskId, instance, item.sha256, raw)

    client = Mock(spec=PlatformClient)
    client.instance = instance
    client.settings = _settings(tmp_path)
    refreshed = (datetime.now(UTC) + timedelta(minutes=5)).isoformat()
    client.fetch_windows.return_value = (refreshed, [])
    client.report.return_value = {
        "leaseExpiresAt": (datetime.now(UTC) + timedelta(seconds=45))
        .isoformat()
        .replace("+00:00", "Z")
    }
    runtime = Mock(spec=RuntimeClient)
    runtime.list_runs.return_value = [
        {
            "runId": run_id,
            "agentInstanceId": instance,
            "assignmentId": item.assignmentId,
            "taskVersion": item.taskVersion,
            "actualState": "RUNNING",
            "phase": "OBSERVING",
            "pid": 1234,
            "firstObservedAt": "2026-12-06T12:00:01Z",
        }
    ]
    runtime.renew_lease.side_effect = RuntimeRejected(409, "run already stopping")
    runtime.update_windows.side_effect = RuntimeUnavailable("fixture window write failed")

    # Save prior RunRecord matching active run_id with reported_running=False.
    from app.supervision.run_helpers import make_run_record

    runs.upsert(
        make_run_record(
            assignment_id=item.assignmentId,
            version=item.taskVersion,
            task_id=item.taskId,
            epoch=item.assignmentEpoch,
            sha256=item.sha256,
            instance=instance,
            run_id=run_id,
            actual_state="RUNNING",
            phase="OBSERVING",
            reported_running=False,
        )
    )

    windows_expiry: dict[str, str | None] = {}
    reconcile_runs(
        client,
        inbox,
        runs,
        runtime,
        [item],
        windows_expiry=windows_expiry,
        accepted_leases=_grant(item),
    )
    persisted = runs.get(item.assignmentId, item.taskVersion)
    assert persisted is not None
    assert persisted.reported_running is True
    assert persisted.last_renewed_at == 0.0 and persisted.lease_until is None
    assert run_id not in windows_expiry

    runtime.renew_lease.side_effect = None
    runtime.update_windows.side_effect = None
    active = item.model_copy(update={"state": "RUNNING", "runId": run_id})
    reconcile_runs(client, inbox, runs, runtime, [active], windows_expiry=windows_expiry)
    assert runtime.renew_lease.call_count == runtime.update_windows.call_count == 2
    assert windows_expiry[run_id] == refreshed


@pytest.mark.django_db
def test_start_reply_loss_keeps_the_same_run_id_in_the_inbox(tmp_path: Path) -> None:
    item, raw = _item_and_raw()
    inbox, runs = TaskInbox(), RunRepository()
    client, runtime = Mock(spec=PlatformClient), Mock(spec=RuntimeClient)
    client.instance = str(uuid4())
    client.settings = _settings(tmp_path)
    client.fetch_stream.return_value = "rtsp://fixture.invalid/stream"
    client.fetch_windows.return_value = (None, [])
    inbox.store(item.assignmentId, item.taskVersion, item.taskId, client.instance, item.sha256, raw)
    runtime.list_runs.return_value = []

    def start(payload: dict[str, object]) -> dict[str, object]:
        persisted = runs.get(item.assignmentId, item.taskVersion)
        assert persisted is not None and persisted.run_id == payload["runId"]
        if runtime.start_run.call_count == 1:
            raise RuntimeUnavailable("fixture lost start response")
        return {"runId": payload["runId"], "actualState": "CONNECTING"}

    runtime.start_run.side_effect = start
    reconcile_runs(client, inbox, runs, runtime, [item], accepted_leases=_grant(item))
    reconcile_runs(client, inbox, RunRepository(), runtime, [item], accepted_leases=_grant(item))
    assert runtime.start_run.call_count == 2
    assert len({call.args[0]["runId"] for call in runtime.start_run.call_args_list}) == 1
