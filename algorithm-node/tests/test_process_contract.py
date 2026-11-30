"""Run these vectors from each project's own working directory and interpreter."""

import asyncio
import json
import logging
import os
import re
import subprocess
import sys
from pathlib import Path

import httpx
from fastapi import FastAPI
from starlette.responses import JSONResponse

from app import observability


def test_redaction_and_logger_lifecycle(tmp_path):
    value = r'token="first\"second" rtsp://demo:sample@camera.example/live Bearer sample-value'
    expected = "token=[REDACTED] rtsp://[REDACTED]@camera.example/live Bearer [REDACTED]"
    assert observability.redact(value) == expected
    assert observability.redact("frame decode complete") == "frame decode complete"
    logger = logging.getLogger()
    initial = (list(logger.handlers), logger.level)
    for _ in range(2):
        previous = observability.configure_logging("fixture", tmp_path, "INFO", 4096, 1)
        try:
            try:
                raise RuntimeError(value)
            except RuntimeError:
                logger.exception(value)
        finally:
            observability.restore_logging(previous)
        assert (logger.handlers, logger.level) == initial
    records = [
        json.loads(line) for line in (tmp_path / "logs/fixture.log").read_text().splitlines()
    ]
    assert len(records) == 2
    for record in records:
        assert {"timestamp", "level", "service", "traceId", "message"} <= record.keys()
        assert record["message"] == expected
        assert "first" not in record["exception"]
        assert "sample-value" not in record["exception"]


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


def test_diagnostics_output_is_local_to_the_selected_interpreter(tmp_path):
    project = Path.cwd()
    prefix = "SF_AGENT_" if project.name == "node-agent" else "SF_RUNTIME_"
    env = {
        name: value
        for name, value in os.environ.items()
        if not name.startswith(("SF_AGENT_", "SF_RUNTIME_", "PYTHONPATH"))
    }
    env.update({"PYTHONPATH": str(project), prefix + "PORT": "18225"})
    command = [sys.executable, "-m", "app.diagnostics"]
    completed = subprocess.run(
        command, cwd=tmp_path, env=env, capture_output=True, text=True, timeout=10
    )
    assert completed.returncode == 0, completed.stderr
    diagnostic = json.loads(completed.stdout)
    assert set(diagnostic) == {
        "python",
        "executable",
        "fastapi",
        "host",
        "port",
        "work_dir",
        "settings",
    }
    assert diagnostic["port"] == 18225
    assert diagnostic["settings"] == "valid"
    assert Path(diagnostic["executable"]).resolve() == Path(sys.executable).resolve()
    env[prefix + "PORT"] = "private-invalid-port"
    rejected = subprocess.run(
        command, cwd=tmp_path, env=env, capture_output=True, text=True, timeout=10
    )
    assert rejected.returncode == 1
    assert rejected.stdout.strip() == "Invalid settings fields: port"
    assert rejected.stderr == ""
