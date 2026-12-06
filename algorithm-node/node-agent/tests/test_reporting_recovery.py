import asyncio
import json
from unittest.mock import Mock
from uuid import uuid4

import pytest
from django.db import connection

from app.config.settings import Settings
from app.platform.task_sync import service
from app.platform.task_sync.status import get_sync_status
from app.platform.transport.client import PlatformClient, RejectedRequest
from app.supervision.runtime_client import RuntimeClient
from app.tasks.inbox.repository import TaskInbox
from app.tasks.models import PlatformSource
from app.tasks.runs.repository import RunRepository


@pytest.mark.django_db(transaction=True)
@pytest.mark.parametrize("database_fault", [True, False])
def test_registration_retries_atomic_setup_and_report_rejection_preserves_task_sync(
    database_fault, tmp_path, monkeypatch
):
    settings = Settings(
        _env_file=None,
        work_dir=tmp_path,
        platform_url="http://127.0.0.1:8080",
        node_id="recovery",
        platform_token="x" * 32,
    )
    client = Mock(spec=PlatformClient, settings=settings, instance=str(uuid4()))
    runtime = Mock(spec=RuntimeClient)
    runtime.list_runs.return_value = []
    runs = RunRepository()
    initialize = runs.initialize
    attempts = []
    snapshots = []
    observed = []
    retries = []

    def prepare(instance):
        attempts.append(instance)
        initialize(instance)
        if database_fault and len(attempts) == 1:
            # A real database error after the source and inbox writes in this transaction.
            with connection.cursor() as cursor:
                cursor.execute("SELECT * FROM missing_during_node_initialization")

    monkeypatch.setattr(runs, "initialize", prepare)

    def request(path, body):
        if path == "/nodes/capabilities":
            snapshots.append(body)
            if not database_fault and len(snapshots) == 2:
                raise RejectedRequest(400, path, "VALIDATION_ERROR")
            return b"{}"
        assert path == "/nodes/sync"
        return json.dumps(
            {"schemaVersion": "1.1", "assignmentRevision": 7, "assignments": [], "hasMore": False}
        ).encode()

    client.request.side_effect = request

    def watch(*args):
        observed.append(get_sync_status())
        if len(observed) == (1 if database_fault else 3):
            raise asyncio.CancelledError

    client.watch.side_effect = watch

    async def backoff(_delay):
        state = get_sync_status()
        retries.append(state["lastError"])
        assert not state["registered"]
        assert not await asyncio.to_thread(PlatformSource.objects.exists)
        assert not snapshots

    monkeypatch.setattr(service.asyncio, "sleep", backoff)
    sample = {
        "models": [
            {"code": "helmet_detector", "name": "安全帽检测", "scenarios": ["helmet_missing"]}
        ],
        "scenarioRevisions": {"helmet_missing": "standard-1"},
        "runningTasks": 0,
        "mode": "worker",
    }
    monkeypatch.setattr("app.nodes.runtime._request", lambda *_: json.dumps(sample).encode())
    with pytest.raises(asyncio.CancelledError):
        asyncio.run(service._sync_loop(client, TaskInbox("recovery"), runs, runtime))
    assert client.register.call_count == (2 if database_fault else 1)
    assert all(
        c.args == ({"helmet_missing": "standard-1"},) for c in client.register.call_args_list
    )
    assert len(attempts) == (2 if database_fault else 1)
    assert len(retries) == int(database_fault)
    assert PlatformSource.objects.get(node_id="recovery").last_sync_at
    assert all(s["registered"] and s["lastSyncAt"] and s["revision"] == 7 for s in observed)
    errors = [s["reportError"] for s in observed]
    assert errors == ([None] if database_fault else [None, "能力上报被拒 (HTTP 400)", None])
    assert all(s["models"] == sample["models"] and s["runningTasks"] == 0 for s in snapshots)
