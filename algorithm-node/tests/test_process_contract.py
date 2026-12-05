"""Run these vectors from each project's own working directory and interpreter."""

import json
import logging
import os
import shutil
import subprocess
import sys
from pathlib import Path
from unittest.mock import Mock

import pytest
from pydantic import ValidationError

from app.config.settings import Settings
from app.diagnostics import logging as observability


def test_service_starts_with_selected_settings(tmp_path, monkeypatch):
    from app import __main__ as service
    from app.config import profile

    prefix = Settings.model_config["env_prefix"]
    (tmp_path / ".env.test").write_text(f"{prefix}PORT=18377\n")
    monkeypatch.setattr(profile, "PROJECT_DIR", tmp_path)
    for key in list(os.environ):
        if key.startswith(prefix):
            monkeypatch.delenv(key)
    monkeypatch.setenv("SF_NODE_ENV", "prod")
    monkeypatch.setattr(sys, "argv", ["app", "--env", "test"])
    runner = Mock()
    monkeypatch.setattr(service.uvicorn, "run", runner)
    service.main()
    assert runner.call_args.kwargs["port"] == 18377
    monkeypatch.setenv("SF_NODE_ENV", "test")
    assert Settings().environment == "test"


def test_named_environment_cli_and_session_selection(tmp_path):
    project = Path.cwd()
    isolated = tmp_path / project.name
    shutil.copytree(project / "app", isolated / "app", ignore=shutil.ignore_patterns("__pycache__"))
    prefix = Settings.model_config["env_prefix"]
    (isolated / ".env").write_text(f"{prefix}PORT=18111\n{prefix}LOG_LEVEL=ERROR\n")
    (isolated / ".env.local").write_text(f"{prefix}PORT=18112\n")
    (isolated / ".env.test").write_text(f"{prefix}PORT=18113\n", encoding="utf-8-sig")
    env = {k: v for k, v in os.environ.items() if not k.startswith(("SF_AGENT_", "SF_RUNTIME_"))}
    env.update(PYTHONPATH=str(isolated), SF_NODE_ENV="test", PYTHONIOENCODING="utf-8")

    def run(module, *args):
        return subprocess.run(
            [sys.executable, "-m", module, *args],
            cwd=tmp_path,
            env=env,
            capture_output=True,
            encoding="utf-8",
            timeout=10,
        )

    result = run("app.diagnostics")
    assert result.returncode == 0, result.stderr
    assert json.loads(result.stdout)["port"] == 18113
    assert json.loads(result.stdout)["environment"] == "test"
    assert json.loads(run("app.diagnostics", "--env", "local").stdout)["port"] == 18112
    (isolated / ".env.local").write_text(f"{prefix}LOG_LEVEL=not-valid\n")
    assert run("app.diagnostics", "--env", "test").returncode == 0
    env[prefix + "PORT"] = "18114"
    assert json.loads(run("app.diagnostics", "--env", "test").stdout)["port"] == 18114
    modules = ["app", "app.diagnostics"]
    if project.name == "node-agent":
        modules += ["app.environment"]
    for module in modules:
        failed = run(module, "--env", "prod")
        assert failed.returncode != 0 and ".env.prod" in failed.stderr
    env["SF_NODE_ENV"] = "../other"
    assert run("app.diagnostics").returncode != 0
    assert not (isolated / ".run").exists()


def test_project_dotenv_files_and_process_precedence(tmp_path, monkeypatch):
    project = Path.cwd()
    files = Settings.model_config["env_file"]
    assert files == (project / ".env", project / ".env.local")
    env, local = (tmp_path / f.name for f in files)
    port_key = Settings.model_config["env_prefix"] + "PORT"
    monkeypatch.delenv(port_key, raising=False)
    env.write_text(f"{port_key}=18501\n", encoding="utf-8-sig")
    assert Settings(_env_file=(env, local)).port == 18501
    local.write_text(f"{port_key}=18502\n", encoding="utf-8")
    assert Settings(_env_file=(env, local)).port == 18502
    monkeypatch.setenv(port_key, "18503")
    assert Settings(_env_file=(env, local)).port == 18503


def test_configured_log_time_preserves_instant_on_console_and_disk(tmp_path, monkeypatch, capsys):
    key = Settings.model_config["env_prefix"] + "LOG_TIMEZONE"
    monkeypatch.delenv(key, raising=False)
    profile = tmp_path / ".env.test"
    logger = logging.getLogger("fixture")
    for offset, expected in (
        ("+08:00", "1970-01-01T08:00:00.125000+08:00"),
        ("-03:30", "1969-12-31T20:30:00.125000-03:30"),
        ("+00:00", "1970-01-01T00:00:00.125000+00:00"),
    ):
        profile.write_text(f"{key}={offset}\n", encoding="utf-8")
        settings = Settings(_env_file=profile)
        previous = observability.configure_logging(
            "clock", tmp_path, "INFO", 4096, 1, settings.log_timezone
        )
        try:
            record = logger.makeRecord("fixture", logging.INFO, "", 1, "sample", (), None)
            record.created = 0.125
            logger.handle(record)
        finally:
            observability.restore_logging(previous)
        assert json.loads(capsys.readouterr().err)["timestamp"] == expected
        last = (tmp_path / "logs/clock.log").read_text(encoding="utf-8").splitlines()[-1]
        assert json.loads(last)["timestamp"] == expected

    monkeypatch.setenv(key, "+25:00")
    with pytest.raises(ValidationError):
        Settings(_env_file=profile)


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


def test_diagnostics_output_is_local_to_the_selected_interpreter(tmp_path):
    project = Path.cwd()
    prefix = "SF_AGENT_" if project.name == "node-agent" else "SF_RUNTIME_"
    env = {
        name: value
        for name, value in os.environ.items()
        if not name.startswith(("SF_AGENT_", "SF_RUNTIME_", "PYTHONPATH")) and name != "SF_NODE_ENV"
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
        "django" if project.name == "node-agent" else "fastapi",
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
