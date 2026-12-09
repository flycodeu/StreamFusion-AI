import asyncio
import os
import re
import subprocess
import sys
from unittest.mock import AsyncMock, Mock

from django.test import Client

from app.config.settings import Settings
from app.console import asgi
from app.diagnostics.logging import trace_id
from app.supervision.instance import AgentAlreadyRunning


def test_health_without_database(client: Client) -> None:
    known = "a" * 32
    reply = client.get("/health", HTTP_X_TRACE_ID=known)
    assert reply.status_code == 200 and reply.headers["X-Trace-Id"] == known
    assert reply.json() == {"status": "UP", "service": "node-agent", "mode": "skeleton"}
    assert client.post("/health").status_code == 405
    assert re.fullmatch(
        "[a-f0-9]{32}", client.get("/unknown", HTTP_X_TRACE_ID="bad").headers["X-Trace-Id"]
    )
    assert trace_id.get() == "-"


def test_sync_runs_once_per_agent_and_stops(monkeypatch, tmp_path) -> None:
    from django.conf import settings

    config = settings.NODE.model_copy(
        update={"work_dir": tmp_path, "platform_url": "https://fixture.test"}
    )
    monkeypatch.setattr(asgi.settings, "NODE", config)
    entered, stopped = asyncio.Event(), asyncio.Event()

    async def sync(node, open_ready):
        assert node is config
        await open_ready.wait()
        entered.set()
        try:
            await asyncio.Event().wait()
        finally:
            stopped.set()

    async def collect(node, on_progress):
        assert node is config
        on_progress()
        await asyncio.Event().wait()

    start_sync = Mock(side_effect=sync)
    start_collector = Mock(side_effect=collect)
    monkeypatch.setattr(asgi, "synchronize", start_sync)
    monkeypatch.setattr(asgi, "collect_runtime_events", start_collector)
    monkeypatch.setattr(asgi, "supervise_local", AsyncMock())

    async def run():
        async def events():
            yield {"type": "lifespan.startup"}
            await asyncio.wait_for(entered.wait(), 2)
            yield {"type": "lifespan.shutdown"}

        messages = events()
        sent = AsyncMock()
        await asgi.application({"type": "lifespan"}, messages.__anext__, sent)
        assert [call.args[0]["type"] for call in sent.await_args_list] == [
            "lifespan.startup.complete",
            "lifespan.shutdown.complete",
        ]

    asyncio.run(run())
    start_sync.assert_called_once()
    start_collector.assert_called_once()
    assert stopped.is_set()


def test_competing_agent_never_starts_sampler_or_sync(monkeypatch) -> None:
    monkeypatch.setattr(
        asgi, "claim_work_directory", Mock(side_effect=AgentAlreadyRunning("already running"))
    )
    sampler_start, sync = Mock(), Mock()
    monkeypatch.setattr(asgi.sampler, "start", sampler_start)
    monkeypatch.setattr(asgi, "synchronize", sync)
    sent = AsyncMock()
    asyncio.run(
        asgi.application(
            {"type": "lifespan"}, AsyncMock(return_value={"type": "lifespan.startup"}), sent
        )
    )
    sent.assert_awaited_once_with({"type": "lifespan.startup.failed", "message": "already running"})
    sampler_start.assert_not_called()
    sync.assert_not_called()


def test_http_requires_successful_lifespan() -> None:
    sent = AsyncMock()
    asyncio.run(asgi.application({"type": "http"}, AsyncMock(), sent))
    assert sent.await_args_list[0].args[0]["status"] == 503


def test_asgi_cold_import_initializes_django_before_models() -> None:
    env = dict(os.environ, DJANGO_SETTINGS_MODULE="tests.django_settings")
    subprocess.run(
        [sys.executable, "-c", "import app.console.asgi"],
        check=True,
        env=env,
    )


def test_lifespan_cancelled_shutdown_completes_cleanup_without_error(monkeypatch, tmp_path) -> None:
    config = Settings(_env_file=None, work_dir=tmp_path, platform_url="", s3_host="")
    monkeypatch.setattr(asgi.settings, "NODE", config)
    monkeypatch.setattr(asgi, "claim_work_directory", Mock())
    sampler_stop = Mock()
    monkeypatch.setattr(asgi.sampler, "start", Mock())
    monkeypatch.setattr(asgi.sampler, "stop", sampler_stop)
    bg_entered = asyncio.Event()
    bg_cancelled = asyncio.Event()
    collector_entered = asyncio.Event()
    collector_stopped = asyncio.Event()

    async def collector(_node, _on_progress):
        collector_entered.set()
        try:
            await asyncio.Event().wait()
        finally:
            collector_stopped.set()

    async def local_bg(_node):
        bg_entered.set()
        try:
            await asyncio.Event().wait()
        except asyncio.CancelledError:
            bg_cancelled.set()
            raise

    monkeypatch.setattr(asgi, "supervise_local", local_bg)
    monkeypatch.setattr(asgi, "collect_runtime_events", collector)
    monkeypatch.setattr(asgi, "synchronize", Mock())

    async def run():
        first = True

        async def receive():
            nonlocal first
            if first:
                first = False
                return {"type": "lifespan.startup"}
            await asyncio.wait_for(bg_entered.wait(), 2)
            await asyncio.wait_for(collector_entered.wait(), 2)
            raise asyncio.CancelledError

        sent = AsyncMock()
        await asgi.application({"type": "lifespan"}, receive, sent)
        assert [call.args[0]["type"] for call in sent.await_args_list] == [
            "lifespan.startup.complete"
        ]
        assert bg_cancelled.is_set()
        assert collector_stopped.is_set()

    asyncio.run(run())
    sampler_stop.assert_called_once()
