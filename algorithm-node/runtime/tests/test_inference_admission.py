"""Exercise admission and recovery separately from hardware-specific model execution."""

import asyncio
from pathlib import Path
from typing import Any
from unittest.mock import patch
from uuid import uuid4

import pytest
from fastapi.testclient import TestClient
from pydantic import SecretStr

from app.config.settings import Settings
from app.core.enums import RunState, RuntimeErrorCode
from app.core.errors import ConflictError, RuntimeDomainError
from app.main import create_app
from app.worker.admission import InferencePolicy, ModelAdmission
from app.worker.process_io import ManagedRun
from app.worker.protocol import RunStatus, StartRunRequest
from app.worker.supervisor import WorkerSupervisor

FIRE = {"fire": ("a" * 64, "v1")}
OTHER = {"other": ("b" * 64, "v1")}


def _settings(tmp_path: Path, **overrides: Any) -> Settings:
    config: dict[str, Any] = {"_env_file": None, "work_dir": tmp_path, **overrides}
    return Settings(**config)


def _request(i: int) -> StartRunRequest:
    return StartRunRequest(
        runId=uuid4(),
        agentInstanceId="test-only",
        assignmentId=str(100 + i),
        taskId=str(i),
        assignmentEpoch=1,
        taskVersion=1,
        sha256="c" * 64,
        spec={},
        streamUrl=SecretStr("rtsp://private-camera/live"),
    )


def _status(req: StartRunRequest) -> RunStatus:
    return RunStatus(
        **req.model_dump(exclude={"runId"}),
        runId=str(req.runId),
        actualState=RunState.PREPARING,
        phase="STARTING",
        startedAt="2026-12-12T00:00:00Z",
        updatedAt="2026-12-12T00:00:00Z",
    )


def test_reservation_is_atomic_across_models_and_metrics_are_scoped(tmp_path: Path) -> None:
    pool = ModelAdmission(_settings(tmp_path))
    a, b = _request(1), _request(2)
    pool.apply(InferencePolicy(version=1, overrides={"fire": 1}), {"fire", "other"})
    assert pool.reserve(a, FIRE) == {"fire": "a" * 64}
    assert pool.reserve(a, FIRE) == {"fire": "a" * 64}
    with pytest.raises(RuntimeDomainError) as denied:
        pool.reserve(b, OTHER | FIRE)
    assert denied.value.code == RuntimeErrorCode.MODEL_CAPACITY_EXCEEDED
    with pytest.raises(ConflictError):
        pool.reserve(b, {"fire": ("a" * 64, "v2")})
    sample = {
        "modelCode": "fire",
        "sha256": "a" * 64,
        "loadCount": 1,
        "bindings": [{"observed": 8}],
    }
    pool.update(str(a.runId), {"models": [sample]})
    pool.update(str(b.runId), {"models": [{**sample, "loadCount": 5}]})
    pool.update(str(a.runId), {"models": [{**sample, "sha256": "d" * 64, "loadCount": 4}]})
    data = pool.snapshot([_status(a)], {"fire", "other"})
    assert "private-camera" not in str(data)
    (instance,) = data["instances"]
    assert instance["loadCount"] == 1
    assert instance["occupied"] == 1
    assert instance["runs"][0]["bindings"] == [{"observed": 8}]
    pool.reserve(b, OTHER)
    pool.release(str(a.runId))
    assert [x["modelCode"] for x in pool.snapshot([], set())["instances"]] == ["other"]


def test_lower_limit_and_restore_validate_ownership_and_expire_missing_runs(tmp_path: Path) -> None:
    settings = _settings(tmp_path)
    pool = ModelAdmission(settings)
    tasks = [_request(i) for i in range(1, 6)]
    for task in tasks:
        pool.reserve(task, FIRE)
    members = pool.snapshot([_status(t) for t in tasks], {"fire"})["instances"][0]["runs"]
    policy = InferencePolicy(
        version=1, defaultLimit=3, protected={"fire": [x["identity"] for x in members]}
    )
    with pytest.raises(ConflictError):
        pool.apply(InferencePolicy(version=1, defaultLimit=3), {"fire"})
    pool.apply(policy, {"fire"})
    for i, free in enumerate([0, 0, 0, 1]):
        pool.apply(policy, {"fire"})
        model = pool.snapshot([_status(t) for t in tasks[i:]], {"fire"})["instances"][0]
        assert (model["occupied"], model["availableSlots"]) == (5 - i, free)
        if not free:
            with pytest.raises(RuntimeDomainError):
                pool.reserve(_request(8), FIRE)
            pool.release(str(tasks[i].runId))
    pool.reserve(_request(8), FIRE)

    restored = ModelAdmission(settings)
    with patch("app.worker.admission.monotonic", return_value=10):
        restored.apply(policy, {"fire"})
        changes: list[dict[str, int | str]] = [
            {"assignmentEpoch": 2},
            {"taskVersion": 2},
            {"assignmentId": "201"},
        ]
        for change in changes:
            with pytest.raises(RuntimeDomainError):
                restored.reserve(_request(1).model_copy(update=change), FIRE)
        restored.reserve(_request(1), FIRE)
        with pytest.raises(ConflictError):
            restored.reserve(_request(1), FIRE)
    with patch("app.worker.admission.monotonic", return_value=71):
        restored.reserve(_request(9), FIRE)
        snapshot = restored.snapshot([], {"fire"})
        assert snapshot["policy"]["protected"] == {}
        assert snapshot["instances"][0]["occupied"] == 2

    changed = ModelAdmission(settings)
    changed.apply(policy, {"fire"})
    replacement = {"fire": ("b" * 64, "v2")}
    for i in range(1, 4):
        changed.reserve(_request(i), replacement)
    assert changed.snapshot([], {"fire"})["policy"]["protected"] == {}
    with pytest.raises(RuntimeDomainError):
        changed.reserve(_request(4), replacement)


def test_handover_keeps_identity_not_running_state(tmp_path: Path) -> None:
    pool = ModelAdmission(_settings(tmp_path))
    tasks = [_request(i) for i in range(1, 6)]
    for task in tasks:
        pool.reserve(task, FIRE)
    members = pool.snapshot([_status(t) for t in tasks], {"fire"})["instances"][0]["runs"]
    keep = [x["identity"] for x in members]
    pool.apply(InferencePolicy(version=1, defaultLimit=3, protected={"fire": keep}), {"fire"})
    for task in tasks:
        pool.release(str(task.runId), handover=True)
    stopped = pool.snapshot([], {"fire"})
    assert not stopped["instances"] and not stopped["occupied"]
    assert sorted(keep) == stopped["policy"]["protected"]["fire"]
    with pytest.raises(RuntimeDomainError):
        pool.reserve(_request(6), FIRE)
    for i in range(1, 6):
        pool.reserve(_request(i), FIRE)
    assert pool.snapshot([], {"fire"})["instances"][0]["occupied"] == 5


@pytest.mark.parametrize("rejoined", [False, True])
def test_late_policy_must_not_drop_pending_recovery_rights(tmp_path: Path, rejoined: bool) -> None:
    original = ModelAdmission(_settings(tmp_path))
    tasks = [_request(1), _request(2)]
    for req in tasks:
        original.reserve(req, FIRE)
    runs = original.snapshot([_status(t) for t in tasks], {"fire"})["instances"][0]["runs"]
    ids = [r["identity"] for r in runs]
    restored = ModelAdmission(_settings(tmp_path))
    restored.apply(InferencePolicy(version=1, defaultLimit=1, protected={"fire": ids}), {"fire"})
    if rejoined:
        restored.reserve(_request(1), FIRE)
    with pytest.raises(ConflictError):
        restored.apply(
            InferencePolicy(version=2, defaultLimit=1, overrides={"other": 3}), {"fire", "other"}
        )
    with pytest.raises(RuntimeDomainError):
        restored.reserve(_request(3), FIRE)
    restored.reserve(_request(2), FIRE)
    # Releasing the excess protection is allowed when the new limit fits all identities.
    restored.apply(InferencePolicy(version=2, defaultLimit=2), {"fire"})
    assert restored.snapshot([], {"fire"})["policy"]["protected"] == {}


def test_single_restart_does_not_clear_another_runs_live_model_metrics(tmp_path: Path) -> None:
    pool = ModelAdmission(_settings(tmp_path))
    a, b = _request(1), _request(2)
    for request in (a, b):
        pool.reserve(request, FIRE)
        pool.update(
            str(request.runId),
            {
                "models": [
                    {
                        "modelCode": "fire",
                        "sha256": "a" * 64,
                        "calls": 3,
                        "bindings": [{"observed": 1}],
                    }
                ]
            },
        )
    pool.update(str(a.runId), {"models": []})
    model = pool.snapshot([_status(a), _status(b)], {"fire"})["instances"][0]
    assert model["calls"] == 3
    assert [run["bindings"] for run in model["runs"]] == [[], [{"observed": 1}]]
    pool.release(str(b.runId))
    assert pool.snapshot([_status(a)], {"fire"})["instances"][0]["calls"] is None


def test_only_one_parallel_start_claims_last_model_seat(tmp_path: Path) -> None:
    async def exercise() -> None:
        sup = WorkerSupervisor(_settings(tmp_path, max_workers=8))
        sup.start()
        barrier = asyncio.Barrier(6)

        async def resolve(_: StartRunRequest) -> dict[str, tuple[str, str]]:
            await barrier.wait()
            return FIRE

        async def supervise(entry: ManagedRun) -> None:
            await entry.stop_event.wait()
            entry.actual_state = RunState.STOPPED
            sup._record_terminated(entry.run_id)

        with (
            patch.object(sup.admission, "resolve", resolve),
            patch.object(sup, "_supervise_run", supervise),
        ):
            try:
                starts = [sup.start_run(_request(i)) for i in range(1, 7)]
                results = await asyncio.wait_for(
                    asyncio.gather(*starts, return_exceptions=True), timeout=5
                )
                (denied,) = [x for x in results if isinstance(x, BaseException)]
                assert isinstance(denied, RuntimeDomainError)
                assert denied.code == RuntimeErrorCode.MODEL_CAPACITY_EXCEEDED
                assert sup.available_slots() == 3
                assert len(sup.list_runs()) == 5
            finally:
                await sup.shutdown()

    asyncio.run(exercise())


def test_inference_api_auth_version_and_bounds(tmp_path: Path) -> None:
    token = "runtime-local-test-token"
    settings = _settings(tmp_path, control_token=SecretStr(token))
    path = "/internal/runtime/v1/inference"
    headers = {"X-Runtime-Token": token}
    with TestClient(create_app(settings)) as client:
        assert client.get(path).status_code == 401
        assert client.post(path + "/policy", json={"version": 1}).status_code == 401
        assert client.get(path, headers=headers).json()["policy"]["defaultLimit"] == 5

        def change(version: int, limit: object) -> int:
            result = client.post(
                path + "/policy", headers=headers, json={"version": version, "defaultLimit": limit}
            )
            return int(result.status_code)

        assert change(1, 8) == 200
        assert change(1, 8) == 200
        assert change(1, 5) == 409
        assert change(0, 5) == 409
        for invalid in (0, 257, True, "5"):
            assert change(2, invalid) in (400, 422)
        assert client.get(path, headers=headers).json()["policy"]["defaultLimit"] == 8
