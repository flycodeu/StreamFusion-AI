"""Shared child lifecycle checks use the real framed pipes, without a model or GPU."""

from __future__ import annotations

import asyncio
import threading
from datetime import UTC, datetime, timedelta
from pathlib import Path
from typing import Any
from uuid import uuid4

import pytest
from fastapi.testclient import TestClient

from app.config.settings import Settings
from app.core.enums import RunState
from app.main import create_app
from app.worker.protocol import ObservationWindow, StartRunRequest
from app.worker.shared_process import scoped_command
from app.worker.supervisor import SupervisorConflict, WorkerSupervisor


def _settings(tmp_path: Path, **overrides: int) -> Settings:
    config: dict[str, Any] = {
        "_env_file": None,
        "work_dir": tmp_path,
        "worker_heartbeat_seconds": 0.1,
        **overrides,
    }
    return Settings(**config)


def _request(index: int) -> StartRunRequest:
    return StartRunRequest(
        runId=uuid4(),
        agentInstanceId="test-agent",
        taskId=str(100 + index),
        taskVersion=1,
        assignmentId=str(900 + index),
        assignmentEpoch=1,
        sha256="a" * 64,
        spec={
            "runtime": {"preview": {"annotatedMode": "ON_DEMAND"}},
            "scenarios": [{"taskScenarioId": "b1", "scenarioCode": "fire_detect"}],
        },
    )


async def _wait(sup: WorkerSupervisor, ids: list[str], state: RunState) -> None:
    async with asyncio.timeout(10):
        while not all(sup._runs[rid].actual_state == state for rid in ids):
            await asyncio.sleep(0.03)


def test_run_windows_preview_and_lease_only_affect_the_target(tmp_path: Path) -> None:
    async def exercise() -> None:
        sup = WorkerSupervisor(_settings(tmp_path))
        sup.start()
        try:
            a, b = _request(1), _request(2)
            a.leaseExpiresAt = datetime.now(UTC) + timedelta(seconds=10)
            aid, bid = str(a.runId), str(b.runId)
            await asyncio.gather(sup.start_run(a), sup.start_run(b))
            await _wait(sup, [aid, bid], RunState.RUNNING)
            left, right = sup._runs[aid], sup._runs[bid]
            proc = left.process
            assert proc is not None and right.process is proc
            assert left.session_id != right.session_id
            assert left.generation == right.generation
            sup._apply_worker_event(
                left,
                {"type": "event", "delivery": {"eventId": "mismatched", "runId": bid}},
            )
            assert not sup.list_pending_events()
            now = datetime.now(UTC)
            window = ObservationWindow(
                start=now.isoformat(), end=(now + timedelta(minutes=2)).isoformat()
            )
            await asyncio.gather(sup.update_windows(aid, [window]), sup.update_windows(bid, []))
            assert left.windows == [window] and not right.windows
            await sup.acquire_preview_lease(aid, viewer_id="watch-a")
            assert not right.preview_viewers
            # An invalid third task must not take the other runs down.
            invalid = _request(3)
            invalid.spec["scenarios"] = []
            await sup.start_run(invalid)
            await _wait(sup, [str(invalid.runId)], RunState.FAILED)
            assert sup._runs[str(invalid.runId)].reason_code == "INVALID_SPEC"
            await sup.renew_lease(aid, datetime.now(UTC) + timedelta(seconds=0.5))
            await _wait(sup, [aid], RunState.STOPPED)
            assert left.reason_code == "LEASE_EXPIRED"
            assert not left.preview_viewers
            assert right.process is proc and right.actual_state == RunState.RUNNING
            assert proc.returncode is None
            # Replayed stop from a previous session must not touch its neighbour.
            stale = scoped_command(right, {"type": "stop"})
            stale["sessionId"] = "expired"
            assert await sup._send_stdin_command(proc, stale)
            await sup.update_windows(bid, [window])
            assert right.windows == [window]
            await sup.stop_run(bid)
            repeated = await sup.stop_run(bid)
            assert repeated and repeated.actualState == RunState.STOPPED
            assert proc.returncode == 0
            snapshot = sup.admission.snapshot(sup.list_runs(), set())
            assert snapshot["occupied"] == 0 and not snapshot["instances"]
            assert snapshot["availableSlots"] == snapshot["maxTasks"]
        finally:
            await sup.shutdown()

    asyncio.run(exercise())


def test_fence_during_model_resolution_prevents_stale_start(
    tmp_path: Path, monkeypatch: pytest.MonkeyPatch
) -> None:
    async def exercise() -> None:
        sup = WorkerSupervisor(_settings(tmp_path))
        resolving, resume = asyncio.Event(), asyncio.Event()

        async def resolve(_request: StartRunRequest) -> dict[str, tuple[str, str]]:
            resolving.set()
            await resume.wait()
            return {}

        monkeypatch.setattr(sup.admission, "resolve", resolve)
        sup.start()
        try:
            start = asyncio.create_task(sup.start_run(_request(1)))
            await asyncio.wait_for(resolving.wait(), timeout=2)
            assert await sup.fence("replacement-agent") == 0
            resume.set()
            with pytest.raises(SupervisorConflict, match="fenced"):
                await start
            assert sup.list_runs() == []
        finally:
            resume.set()
            await sup.shutdown()

    asyncio.run(exercise())


def test_mixed_five_runs_return_all_model_and_node_slots(
    tmp_path: Path, monkeypatch: pytest.MonkeyPatch
) -> None:
    async def exercise() -> None:
        sup = WorkerSupervisor(_settings(tmp_path, max_workers=5))

        async def resolve(_request: StartRunRequest) -> dict[str, tuple[str, str]]:
            return {"fire": ("a" * 64, "test-input")}

        monkeypatch.setattr(sup.admission, "resolve", resolve)
        sup.start()
        try:
            requests = [_request(i) for i in range(5)]
            for i, req in enumerate(requests[1:], start=1):
                req.taskId = req.assignmentId = f"local-{i}"
                req.agentInstanceId = "local-agent"
            ids = [str(req.runId) for req in requests]
            await asyncio.gather(*(sup.start_run(req) for req in requests))
            await _wait(sup, ids, RunState.RUNNING)
            for released, run_id in enumerate(reversed(ids), start=1):
                await sup.stop_run(run_id)
                again = await sup.stop_run(run_id)
                assert again and again.actualState == RunState.STOPPED
                snapshot = sup.admission.snapshot(sup.list_runs(), {"fire"})
                occupied = 5 - released
                assert snapshot["occupied"] == occupied
                assert snapshot["availableSlots"] == released
                if occupied:
                    assert snapshot["instances"][0]["occupied"] == occupied
                else:
                    assert snapshot["instances"] == []
        finally:
            await sup.shutdown()

    asyncio.run(exercise())


def test_stopping_run_reserves_slot_and_retries_do_not_block_peer(
    tmp_path: Path, monkeypatch: pytest.MonkeyPatch
) -> None:
    async def exercise() -> None:
        sup = WorkerSupervisor(_settings(tmp_path, max_workers=2))
        a, b = _request(1), _request(2)
        aid, bid = str(a.runId), str(b.runId)
        draining, resume = threading.Event(), threading.Event()
        recovered: list[str] = []

        def recover(run_id: str) -> None:
            recovered.append(run_id)
            if run_id == aid:
                draining.set()
                assert resume.wait(timeout=5)

        monkeypatch.setattr(sup._event_queue, "recover_finished_run", recover)
        sup.start()
        try:
            await asyncio.gather(sup.start_run(a), sup.start_run(b))
            await _wait(sup, [aid, bid], RunState.RUNNING)
            first = asyncio.create_task(sup.stop_run(aid))
            assert await asyncio.to_thread(draining.wait, 3)
            retry = asyncio.create_task(sup.stop_run(aid))
            await sup.update_windows(bid, [])
            assert not first.done() and not retry.done()
            assert sup._runs[aid].actual_state == RunState.STOPPING
            assert sup.available_slots() == 0
            resume.set()
            results = await asyncio.gather(first, retry)
            assert all(item and item.actualState == RunState.STOPPED for item in results)
            assert sup.available_slots() == 1
            assert recovered == [aid]
            assert sup._runs[bid].actual_state == RunState.RUNNING
        finally:
            resume.set()
            await sup.shutdown()

    asyncio.run(exercise())


def test_agent_restart_handover_and_fence_restore_only_previous_assignments(
    tmp_path: Path, monkeypatch: pytest.MonkeyPatch
) -> None:
    async def resolve(_request: StartRunRequest) -> dict[str, tuple[str, str]]:
        return {"fire": ("a" * 64, "test-input")}

    app = create_app(_settings(tmp_path))
    root = "/internal/runtime/v1"
    with TestClient(app) as api:
        monkeypatch.setattr(app.state.supervisor.admission, "resolve", resolve)
        tasks = [_request(i) for i in range(5)]
        for i, task in enumerate(tasks):
            if i < 2:
                task.taskId = task.assignmentId = f"local-{i + 1}"
                task.agentInstanceId = "local-before"
            assert api.post(f"{root}/runs", json=task.model_dump(mode="json")).status_code == 201
        first = api.get(f"{root}/inference").json()["instances"][0]
        protected = [r["identity"] for r in first["runs"]]
        policy = {"version": 1, "defaultLimit": 3, "protected": {"fire": protected}}
        assert api.post(f"{root}/inference/policy", json=policy).status_code == 200
        # Graceful shutdown of two runs, then an abrupt Agent loss leaving three to fence.
        for task in [tasks[0], tasks[2]]:
            delete = api.delete(f"{root}/runs/{task.runId}?handover=true")
            assert delete.json()["actualState"] == "STOPPED"
        for scope, instance, expected in [("LOCAL", "local-after", 1), ("PLATFORM", "after", 2)]:
            fence = api.post(f"{root}/fence", json={"scope": scope, "agentInstanceId": instance})
            assert fence.json()["fenced"] == expected
        stopped = api.get(f"{root}/inference").json()
        assert not stopped["instances"] and not stopped["occupied"]
        assert set(stopped["policy"]["protected"]["fire"]) == set(protected)
        for i, task in enumerate(tasks):
            task.runId = uuid4()
            task.agentInstanceId = "local-after" if i < 2 else "after"
            data = task.model_dump(mode="json")
            if i == 0:
                denied = api.post(f"{root}/runs", json={**data, "assignmentEpoch": 2})
                assert denied.status_code == 503
                assert denied.json()["code"] == "MODEL_CAPACITY_EXCEEDED"
            assert api.post(f"{root}/runs", json=data).status_code == 201
        restored = api.get(f"{root}/inference").json()["instances"][0]
        assert (restored["occupied"], restored["limit"]) == (5, 3)
        # A normal manual stop releases this entitlement immediately, even on the same version.
        assert api.delete(f"{root}/runs/{tasks[0].runId}").status_code == 200
        tasks[0].runId = uuid4()
        retry = api.post(f"{root}/runs", json=tasks[0].model_dump(mode="json"))
        assert retry.status_code == 503
        assert retry.json()["code"] == "MODEL_CAPACITY_EXCEEDED"


def test_process_loss_charges_one_budget_and_skips_revoked_members(tmp_path: Path) -> None:
    async def exercise() -> None:
        sup = WorkerSupervisor(
            _settings(tmp_path, max_restarts=1),
            backoff_base_seconds=0.5,
        )
        sup.start()
        try:
            requests = [_request(i) for i in range(3)]
            ids = [str(req.runId) for req in requests]
            await asyncio.gather(*(sup.start_run(req) for req in requests))
            await _wait(sup, ids, RunState.RUNNING)
            a, b, c = [sup._runs[r] for r in ids]
            old = a.process
            assert old and b.process is old and c.process is old
            delayed = scoped_command(a, {"type": "stop"})
            old.kill()
            await _wait(sup, ids, RunState.RECONNECTING)
            await sup.stop_run(ids[2])
            await _wait(sup, ids[:2], RunState.RUNNING)
            assert c.actual_state == RunState.STOPPED
            assert a.restart_count == b.restart_count == 1
            new = a.process
            assert new and new is b.process and new is not old
            assert delayed["generation"] != a.generation
            delayed["sessionId"] = a.session_id
            assert await sup._send_stdin_command(new, delayed)
            await sup.update_windows(ids[0], [])
            new.kill()
            await _wait(sup, ids[:2], RunState.FAILED)
            assert a.phase == b.phase == "CIRCUIT_OPEN"
            assert sup.active_run_count() == 0
            assert c.restart_count == 1
        finally:
            await sup.shutdown()

    asyncio.run(exercise())
