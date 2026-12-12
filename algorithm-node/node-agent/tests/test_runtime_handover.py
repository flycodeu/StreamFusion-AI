"""Agent ownership changes preserve lowered model limits only for restart recovery."""

from __future__ import annotations

import asyncio
from unittest.mock import AsyncMock, Mock, patch

from app.platform.task_sync import service
from app.supervision.runtime_client import RuntimeClient
from app.tasks.local.supervisor import LOCAL_INSTANCE, _stop_owned_local_runs


def test_owned_shutdown_requests_handover_but_revocation_and_user_stop_do_not() -> None:
    settings = Mock(runtime_port=8101, runtime_token=None)
    runtime = RuntimeClient(settings)
    runs = [
        {"assignmentId": "local-1", "agentInstanceId": LOCAL_INSTANCE, "runId": "local"},
        {"assignmentId": "123", "agentInstanceId": "old", "runId": "platform"},
        {"assignmentId": "124", "agentInstanceId": "other", "runId": "unrelated"},
    ]
    data = {"items": [{**run, "actualState": "RUNNING"} for run in runs]}

    async def registered(*args: object, registration: asyncio.Event) -> None:
        registration.set()

    with (
        patch.object(runtime, "_request", return_value=data) as request,
        patch.object(service, "PlatformClient", return_value=Mock(instance="old")),
        patch.object(service, "RuntimeClient", return_value=runtime),
        patch("app.platform.task_sync.service.sources.source_key", return_value="test"),
        patch.object(service, "_sync_loop", registered),
        patch.object(service, "poll_events", AsyncMock()),
    ):
        _stop_owned_local_runs(runtime)
        asyncio.run(service.synchronize(settings))
        service._stop_owned_runs(runtime, "old")
        runtime.stop_run("manual")

    deletes = [c.args[1] for c in request.call_args_list if c.args[0] == "DELETE"]
    assert deletes == [
        "/internal/runtime/v1/runs/local?handover=true",
        "/internal/runtime/v1/runs/platform?handover=true",
        "/internal/runtime/v1/runs/platform",
        "/internal/runtime/v1/runs/manual",
    ]
