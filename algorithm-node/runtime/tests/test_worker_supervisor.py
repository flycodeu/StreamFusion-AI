from __future__ import annotations

import sys
import time
from datetime import UTC, datetime, timedelta
from pathlib import Path
from unittest.mock import AsyncMock
from uuid import uuid4

import pytest
from fastapi.testclient import TestClient
from pydantic import ValidationError

from app.main import create_app
from app.settings import Settings


def _sample_run_payload(
    *,
    run_id: str | None = None,
    instance_id: str = "agent-inst-1",
    assignment_id: str = "9001",
    task_id: str = "1001",
    version: int = 1,
    stream_url: str | None = None,
    name: str = "安全帽检测-东门",
    windows: list[dict[str, str]] | None = None,
) -> dict[str, object]:
    return {
        "runId": run_id or str(uuid4()),
        "agentInstanceId": instance_id,
        "assignmentId": assignment_id,
        "taskId": task_id,
        "taskVersion": version,
        "assignmentEpoch": 1,
        "sha256": "a" * 64,
        "spec": {
            "schemaVersion": "2.1",
            "name": name,
            "assignmentId": assignment_id,
            "taskId": task_id,
            "taskVersion": version,
            "assignmentEpoch": 1,
            "scenarios": [{"scenarioCode": "helmet_missing", "parameterRevision": "standard-1"}],
        },
        "streamUrl": stream_url,
        "windows": windows if windows is not None else [],
    }


def _wait_for_state(
    client: TestClient,
    run_id: str,
    target_states: set[str],
    *,
    headers: dict[str, str] | None = None,
    timeout: float = 8.0,
) -> dict[str, object]:
    deadline = time.monotonic() + timeout
    last: dict[str, object] = {}
    while time.monotonic() < deadline:
        resp = client.get(f"/internal/runtime/v1/runs/{run_id}", headers=headers or {})
        assert resp.status_code == 200
        last = resp.json()
        if last.get("actualState") in target_states:
            return last
        time.sleep(0.08)
    raise AssertionError(f"Run {run_id} did not reach {target_states}; last={last}")


def test_worker_stops_at_last_confirmed_lease(tmp_path: Path) -> None:
    settings = Settings(_env_file=None, work_dir=tmp_path, worker_heartbeat_seconds=0.2)
    payload = _sample_run_payload()
    run_id = str(payload["runId"])
    endpoint = f"/internal/runtime/v1/runs/{run_id}/lease"
    with TestClient(create_app(settings)) as client:
        payload["leaseExpiresAt"] = (datetime.now(UTC) - timedelta(seconds=1)).isoformat()
        assert client.post("/internal/runtime/v1/runs", json=payload).status_code == 409
        initial = datetime.now(UTC) + timedelta(seconds=2)
        payload["leaseExpiresAt"] = initial.isoformat()
        assert client.post("/internal/runtime/v1/runs", json=payload).status_code == 201
        _wait_for_state(client, run_id, {"RUNNING"})
        deadline = (initial + timedelta(seconds=2)).isoformat()
        assert client.put(endpoint, json={"leaseExpiresAt": deadline}).status_code == 200
        time.sleep(max(0, (initial - datetime.now(UTC)).total_seconds()) + 0.15)
        assert client.get(f"/internal/runtime/v1/runs/{run_id}").json()["actualState"] == "RUNNING"
        stopped = _wait_for_state(client, run_id, {"STOPPED"})
        assert stopped["reasonCode"] == "LEASE_EXPIRED"
        assert stopped["pid"] is None
        assert client.put(endpoint, json={"leaseExpiresAt": deadline}).status_code == 409


def test_worker_lifecycle_idempotency_capabilities_and_auth(tmp_path: Path) -> None:
    token = "local_runtime_secret_token_123456"
    settings = Settings(
        _env_file=None,
        work_dir=tmp_path,
        control_token=token,
        worker_heartbeat_seconds=0.2,
    )
    headers = {"X-Runtime-Token": token}
    payload = _sample_run_payload()
    run_id = str(payload["runId"])

    with TestClient(create_app(settings)) as client:
        # Unauthenticated or wrong token is rejected across all /internal/runtime/v1/* endpoints.
        assert client.get("/internal/runtime/v1/runs").status_code == 401
        assert client.get(f"/internal/runtime/v1/runs/{run_id}").status_code == 401
        assert (
            client.post(
                f"/internal/runtime/v1/runs/{run_id}/windows", json={"windows": []}
            ).status_code
            == 401
        )
        assert client.delete(f"/internal/runtime/v1/runs/{run_id}").status_code == 401
        assert (
            client.post("/internal/runtime/v1/fence", json={"agentInstanceId": "a"}).status_code
            == 401
        )
        assert (
            client.post(
                "/internal/runtime/v1/runs",
                json=payload,
                headers={"X-Runtime-Token": "wrong_token_value_12345"},
            ).status_code
            == 401
        )

        # Authenticated start spawns a real worker subprocess (even with UTF-8 Chinese spec).
        started = client.post("/internal/runtime/v1/runs", json=payload, headers=headers)
        assert started.status_code == 201
        assert started.json()["runId"] == run_id

        # Idempotent replay returns 200 with the same run.
        replayed = client.post("/internal/runtime/v1/runs", json=payload, headers=headers)
        assert replayed.status_code == 200
        assert replayed.json()["runId"] == run_id

        # Conflicting metadata under the same runId returns 409.
        conflict = client.post(
            "/internal/runtime/v1/runs",
            json={**payload, "taskVersion": 2},
            headers=headers,
        )
        assert conflict.status_code == 409

        running = _wait_for_state(client, run_id, {"RUNNING"}, headers=headers)
        assert running["phase"] == "IDLE_WINDOW"
        assert running["lastFrameAt"] is None
        assert running["lastInferenceAt"] is None
        assert isinstance(running["pid"], int) and running["pid"] > 0
        assert running["lastHealthyAt"] is not None

        # /capabilities reflects live runningTasks count without fake fallback models.
        caps = client.get("/capabilities").json()
        assert caps["mode"] == "worker"
        assert caps["runningTasks"] == 1
        assert caps["models"] == []
        assert caps["scenarioRevisions"] == {}

        # Graceful stop terminates worker and updates runningTasks back to 0.
        stopped = client.delete(f"/internal/runtime/v1/runs/{run_id}", headers=headers)
        assert stopped.status_code == 200
        assert stopped.json()["actualState"] == "STOPPED"
        assert client.get("/capabilities").json()["runningTasks"] == 0


def test_fence_stops_runs_from_previous_agent_instance_and_rejects_late_starts(
    tmp_path: Path,
) -> None:
    settings = Settings(_env_file=None, work_dir=tmp_path, worker_heartbeat_seconds=0.2)
    payload_old = _sample_run_payload(instance_id="agent-old", assignment_id="9010", task_id="1010")
    payload_new = _sample_run_payload(instance_id="agent-new", assignment_id="9011", task_id="1011")

    with TestClient(create_app(settings)) as client:
        assert client.post("/internal/runtime/v1/runs", json=payload_old).status_code == 201
        assert client.post("/internal/runtime/v1/runs", json=payload_new).status_code == 201
        _wait_for_state(client, str(payload_old["runId"]), {"RUNNING"})
        _wait_for_state(client, str(payload_new["runId"]), {"RUNNING"})

        fenced = client.post("/internal/runtime/v1/fence", json={"agentInstanceId": "agent-new"})
        assert fenced.status_code == 200
        assert fenced.json() == {"fenced": 1}

        old_status = client.get(f"/internal/runtime/v1/runs/{payload_old['runId']}").json()
        new_status = client.get(f"/internal/runtime/v1/runs/{payload_new['runId']}").json()
        assert old_status["actualState"] == "STOPPED"
        assert new_status["actualState"] == "RUNNING"

        # Late start from fenced instance is rejected with 409.
        late = _sample_run_payload(instance_id="agent-old", assignment_id="9012", task_id="1012")
        assert client.post("/internal/runtime/v1/runs", json=late).status_code == 409


def test_crash_circuit_breaker_and_stderr_secret_redaction(tmp_path: Path) -> None:
    crash_script = tmp_path / "crash_worker.py"
    crash_script.write_text(
        "import sys\n"
        "sys.stdin.readline()\n"
        "sys.stderr.write("
        "'failed opening rtsp://root:topsecret@10.0.0.9/live token=abc123456\\n'"
        ")\n"
        "sys.stderr.flush()\n"
        "sys.exit(1)\n",
        encoding="utf-8",
    )
    settings = Settings(
        _env_file=None,
        work_dir=tmp_path,
        max_restarts=1,
        restart_window_seconds=60,
    )
    payload = _sample_run_payload(
        assignment_id="9020",
        task_id="1020",
        stream_url="rtsp://admin:supersecret@192.168.1.10/stream",
    )
    run_id = str(payload["runId"])

    app = create_app(
        settings,
        worker_command_factory=lambda _req: [sys.executable, str(crash_script)],
        worker_backoff_base_seconds=0.05,
    )
    with TestClient(app) as client:
        assert client.post("/internal/runtime/v1/runs", json=payload).status_code == 201
        failed = _wait_for_state(client, run_id, {"FAILED"}, timeout=8.0)
        assert failed["reasonCode"] == "WORKER_CRASHED"
        assert failed["restartCount"] == 1
        assert failed["exitCode"] == 1
        assert "topsecret" not in str(failed["stderrTail"])
        assert "abc123456" not in str(failed["stderrTail"])
        assert "[REDACTED]" in str(failed["stderrTail"])


def test_overlong_stderr_line_does_not_leak_secret_tail_and_worker_cannot_spoof_stopped(
    tmp_path: Path,
) -> None:
    spoof_script = tmp_path / "spoof_worker.py"
    spoof_script.write_text(
        "import json, sys, time\n"
        "sys.stdin.readline()\n"
        "sys.stderr.write(('A' * 70000) + 'rtsp://user:leaked_overlong@10.0.0.1/s\\n')\n"
        "sys.stderr.flush()\n"
        "sys.stdout.write(json.dumps({'state': 'STOPPED', 'phase': 'FAKE'}) + '\\n')\n"
        "sys.stdout.flush()\n"
        "time.sleep(0.2)\n"
        "sys.stdout.write(json.dumps({'state': 'RUNNING', 'phase': 'OBSERVING'}) + '\\n')\n"
        "sys.stdout.flush()\n"
        "time.sleep(5)\n",
        encoding="utf-8",
    )
    settings = Settings(_env_file=None, work_dir=tmp_path, stop_grace_seconds=0.5)
    payload = _sample_run_payload(assignment_id="9025", task_id="1025")
    run_id = str(payload["runId"])
    app = create_app(
        settings,
        worker_command_factory=lambda _req: [sys.executable, str(spoof_script)],
        worker_backoff_base_seconds=0.05,
    )
    with TestClient(app) as client:
        assert client.post("/internal/runtime/v1/runs", json=payload).status_code == 201
        running = _wait_for_state(client, run_id, {"RUNNING"}, timeout=8.0)
        assert "leaked_overlong" not in str(running["stderrTail"])
        assert client.delete(f"/internal/runtime/v1/runs/{run_id}").status_code == 200


def test_watchdog_detects_stalled_worker_and_opens_circuit(tmp_path: Path) -> None:
    stall_script = tmp_path / "stall_worker.py"
    stall_script.write_text(
        "import sys, time\nsys.stdin.readline()\ntime.sleep(30)\n",
        encoding="utf-8",
    )
    settings = Settings(
        _env_file=None,
        work_dir=tmp_path,
        max_restarts=0,
        worker_heartbeat_seconds=0.1,
        stall_timeout_seconds=0.6,
        stop_grace_seconds=0.5,
    )
    payload = _sample_run_payload(assignment_id="9030", task_id="1030")
    run_id = str(payload["runId"])

    app = create_app(
        settings,
        worker_command_factory=lambda _req: [sys.executable, str(stall_script)],
        worker_backoff_base_seconds=0.05,
    )
    with TestClient(app) as client:
        assert client.post("/internal/runtime/v1/runs", json=payload).status_code == 201
        failed = _wait_for_state(client, run_id, {"FAILED"}, timeout=8.0)
        assert failed["reasonCode"] == "WORKER_STALLED"
        assert failed["phase"] == "CIRCUIT_OPEN"


def test_max_workers_503_invalid_spec_exit2_and_live_observation_windows(
    tmp_path: Path, monkeypatch: pytest.MonkeyPatch
) -> None:
    bad_spec_script = tmp_path / "exit2_worker.py"
    bad_spec_script.write_text("import sys; sys.stdin.readline(); sys.exit(2)\n", encoding="utf-8")

    # 1. Exit code 2 fails immediately with INVALID_SPEC and 0 restarts.
    settings_exit2 = Settings(_env_file=None, work_dir=tmp_path, max_restarts=3)
    p_exit2 = _sample_run_payload(assignment_id="9040", task_id="1040")
    app_exit2 = create_app(
        settings_exit2,
        worker_command_factory=lambda _req: [sys.executable, str(bad_spec_script)],
    )
    with TestClient(app_exit2) as client:
        assert client.post("/internal/runtime/v1/runs", json=p_exit2).status_code == 201
        failed = _wait_for_state(client, str(p_exit2["runId"]), {"FAILED"}, timeout=6.0)
        assert failed["reasonCode"] == "INVALID_SPEC"
        assert failed["restartCount"] == 0

    # 2. Naive observation window timestamp is rejected with 422, active/past switch dynamically,
    #    and max_workers=1 rejects 2nd run with 503.
    past_start = (datetime.now(UTC) - timedelta(hours=2)).isoformat().replace("+00:00", "Z")
    past_end = (datetime.now(UTC) - timedelta(hours=1)).isoformat().replace("+00:00", "Z")
    now_start = (datetime.now(UTC) - timedelta(minutes=5)).isoformat().replace("+00:00", "Z")
    now_end = (datetime.now(UTC) + timedelta(minutes=5)).isoformat().replace("+00:00", "Z")

    settings_cap = Settings(
        _env_file=None,
        work_dir=tmp_path,
        max_workers=1,
        worker_heartbeat_seconds=0.15,
    )
    p1 = _sample_run_payload(
        assignment_id="9041",
        task_id="1041",
        windows=[{"start": past_start, "end": past_end}],
    )
    p_naive = _sample_run_payload(
        assignment_id="9042",
        task_id="1042",
        windows=[{"start": "2026-12-06T08:00:00", "end": "2026-12-06T09:00:00"}],
    )
    p2 = _sample_run_payload(assignment_id="9043", task_id="1043")

    app = create_app(settings_cap)
    with TestClient(app) as client:
        assert client.post("/internal/runtime/v1/runs", json=p_naive).status_code == 422
        assert client.post("/internal/runtime/v1/runs", json=p1).status_code == 201
        assert client.post("/internal/runtime/v1/runs", json=p2).status_code == 503
        slots = client.get("/capabilities").json()
        assert (slots["maxTasks"], slots["availableSlots"]) == (1, 0)

        idle = _wait_for_state(client, str(p1["runId"]), {"RUNNING"}, timeout=6.0)
        assert idle["phase"] == "IDLE_WINDOW"

        window_route = f"/internal/runtime/v1/runs/{p1['runId']}/windows"
        new_window = {"windows": [{"start": now_start, "end": now_end}]}
        with monkeypatch.context() as interrupted:
            interrupted.setattr(
                app.state.supervisor, "_send_stdin_command", AsyncMock(return_value=False)
            )
            assert client.post(window_route, json=new_window).status_code == 409
            assert app.state.supervisor._runs[str(p1["runId"])].windows[0].start == past_start

        assert client.post(window_route, json=new_window).status_code == 200
        deadline = time.monotonic() + 5.0
        saw_observing = False
        while time.monotonic() < deadline:
            cur = client.get(f"/internal/runtime/v1/runs/{p1['runId']}").json()
            if cur.get("phase") == "OBSERVING":
                saw_observing = True
                break
            time.sleep(0.08)
        assert saw_observing


def test_stop_during_spawn_race_leaves_no_orphan_and_settings_validation(
    tmp_path: Path,
) -> None:
    # Non-loopback host requires control_token.
    with pytest.raises(ValidationError):
        Settings(_env_file=None, work_dir=tmp_path, host="0.0.0.0", control_token=None)
    Settings(
        _env_file=None,
        work_dir=tmp_path,
        host="0.0.0.0",
        control_token="secure_runtime_token_123456",
    )
    with pytest.raises(ValidationError):
        Settings(
            _env_file=None,
            work_dir=tmp_path,
            worker_heartbeat_seconds=5.0,
            stall_timeout_seconds=5.0,
        )

    settings = Settings(_env_file=None, work_dir=tmp_path, worker_heartbeat_seconds=0.2)
    payload = _sample_run_payload(assignment_id="9050", task_id="1050")
    run_id = str(payload["runId"])
    with TestClient(create_app(settings)) as client:
        # Immediately delete right after start_run returns (while spawn/bootstrap is in flight).
        assert client.post("/internal/runtime/v1/runs", json=payload).status_code == 201
        deleted = client.delete(f"/internal/runtime/v1/runs/{run_id}")
        assert deleted.status_code == 200
        assert deleted.json()["actualState"] == "STOPPED"
        assert client.get("/capabilities").json()["runningTasks"] == 0
        # Supervisor should have 0 active runs.
        assert client.get("/internal/runtime/v1/runs").json()["runningTasks"] == 0
