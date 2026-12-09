import asyncio
import logging
import re
from pathlib import Path

import httpx
from fastapi import FastAPI
from fastapi.testclient import TestClient
from starlette.responses import JSONResponse

from app import observability
from app.config.settings import Settings
from app.main import create_app


def test_concurrent_trace_context_and_error_responses(caplog):
    application = FastAPI()
    application.add_middleware(observability.RequestLoggingMiddleware)
    entered = [asyncio.Event(), asyncio.Event()]
    ids = ["0123456789abcdef0123456789abcdef", "abcdef0123456789abcdef0123456789"]

    @application.get("/interleave/{slot}")
    async def interleave(slot: int):
        entered[slot].set()
        await entered[1 - slot].wait()
        logging.getLogger("fixture").warning("%d=%s", slot, observability.trace_id.get())
        return JSONResponse(observability.error_body("FIXTURE", "fixture"), status_code=409)

    @application.get("/fail")
    async def fail():
        raise RuntimeError("password=example-secret")

    async def exercise():
        transport = httpx.ASGITransport(app=application)
        async with httpx.AsyncClient(transport=transport, base_url="http://fixture") as client:
            replies = await asyncio.wait_for(
                asyncio.gather(
                    *[
                        client.get(f"/interleave/{i}", headers={"X-Trace-Id": trace})
                        for i, trace in enumerate(ids)
                    ]
                ),
                timeout=2,
            )
            for trace, reply in zip(ids, replies, strict=True):
                assert reply.status_code == 409
                assert reply.headers["x-trace-id"] == reply.json()["traceId"] == trace
            for headers in ({}, {"X-Trace-Id": "invalid"}):
                response = await client.get("/fail", headers=headers)
                assert response.status_code == 500
                trace = response.headers["x-trace-id"]
                assert re.fullmatch("[a-f0-9]{32}", trace)
                assert response.json()["traceId"] == trace
                assert "example-secret" not in response.text
            assert observability.trace_id.get() == "-"

    asyncio.run(exercise())
    assert all(f"{i}={trace}" in caplog.messages for i, trace in enumerate(ids))
    assert Path(observability.__file__).resolve().parent == Path.cwd() / "app"


def test_only_fast_successful_empty_event_polls_use_debug(tmp_path, monkeypatch, caplog):
    token = "local-fixture-token"
    application = create_app(Settings(_env_file=None, work_dir=tmp_path, control_token=token))
    request_log = "streamfusion.request"
    caplog.set_level(logging.DEBUG, logger=request_log)
    # Durations in seconds for the empty, nonempty, slow empty, unauthorized and health requests.
    readings = iter([0, 0.01, 1, 1.01, 2, 2.5, 3, 3.01, 4, 4.01])
    monkeypatch.setattr("app.diagnostics.logging.monotonic", lambda: next(readings))
    batches = iter([[], [{"eventId": "sample"}], []])
    monkeypatch.setattr(
        application.state.supervisor, "list_pending_events", lambda **_: next(batches)
    )
    trace = "a" * 32
    headers = {"X-Runtime-Token": token, "X-Trace-Id": trace}
    client = TestClient(application)
    route = "/internal/runtime/v1/events/pending"
    try:
        for items in ([], [{"eventId": "sample"}], []):
            reply = client.get(route, headers=headers)
            assert reply.json() == {"items": items}
            assert reply.headers["x-trace-id"] == trace
        assert client.get(route).status_code == 401
        assert client.get("/health").status_code == 200
    finally:
        client.close()
    levels = [r.levelname for r in caplog.records if r.name == request_log]
    assert levels == ["DEBUG", "INFO", "INFO", "INFO", "INFO"]
