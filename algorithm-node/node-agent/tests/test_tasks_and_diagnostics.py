import json
import logging
from pathlib import Path
from unittest.mock import Mock

import pytest
from django.urls import reverse
from pydantic import SecretStr

from app.accounts.models import NodeUser
from app.config.settings import Settings
from app.environment import views as env_views
from app.environment.discovery import mysql
from app.environment.service import Environment
from app.resources import instance as res_instance
from app.tasks.inbox.repository import TaskInbox


@pytest.mark.django_db
def test_tasks_page_and_spec_redaction(client, settings, tmp_path: Path) -> None:
    tasks_url = reverse("admin:node_tasks")
    assert "login" in client.get(tasks_url).url

    inbox_path = tmp_path / "task-inbox.sqlite3"
    inbox = TaskInbox(inbox_path)
    inbox.initialize("inst-01")
    spec = {
        "taskId": "task-cam-01",
        "assignmentId": "assign-01",
        "taskVersion": 2,
        "scenarios": [{"scenarioCode": "helmet_missing", "parameterRevision": "standard-1"}],
        "rtspUrl": "rtsp://admin:hidden-rtsp-pass@10.0.0.9/live",
    }
    inbox.store(
        "assign-01",
        2,
        "task-cam-01",
        "inst-01",
        "abcdef1234567890fedcba",
        json.dumps(spec, ensure_ascii=False).encode("utf-8"),
    )

    settings.NODE = Settings(_env_file=None, work_dir=tmp_path)
    NodeUser.objects.create_user("view", password="viewPass123")
    assert client.login(username="view", password="viewPass123")

    response = client.get(tasks_url)
    assert response.status_code == 200
    html = response.content.decode()
    assert "节点任务" in html
    assert "task-cam-01" in html
    assert "helmet_missing" in html
    assert "已接收（期望运行）" in html
    assert "未接入执行器" in html
    assert "hidden-rtsp-pass" not in html


@pytest.mark.django_db
def test_diagnostics_export_download_and_redaction(
    client, settings, tmp_path: Path, monkeypatch: pytest.MonkeyPatch, caplog
) -> None:
    from django.db import OperationalError

    export_url = reverse("admin:diagnostics_export")
    assert "login" in client.get(export_url).url

    offline = Mock()
    offline.cursor.side_effect = OperationalError(2003, "db offline")
    monkeypatch.setattr(mysql, "connection", offline)

    isolated = Settings(
        _env_file=None,
        work_dir=tmp_path,
        mysql_password=SecretStr("hidden-diag-secret"),
        redis_password=SecretStr("hidden-diag-secret"),
        zlm_secret=SecretStr("hidden-diag-secret"),
        s3_host="",
    )
    settings.NODE = isolated
    monkeypatch.setattr(env_views, "discovery", Environment(isolated))
    monkeypatch.setattr(
        res_instance.sampler,
        "sample",
        lambda force=False: {"host": "node-diag", "cpuPercent": 15.0},
    )

    NodeUser.objects.create_user("view", password="viewPass123")
    assert client.login(username="view", password="viewPass123")

    with caplog.at_level(logging.INFO, logger="streamfusion.audit"):
        response = client.get(export_url)

    assert response.status_code == 200
    assert "attachment" in response["Content-Disposition"]
    assert "no-store" in response["Cache-Control"]
    raw = response.content.decode("utf-8")
    assert "hidden-diag-secret" not in raw
    payload = json.loads(raw)
    assert {"generatedAt", "node", "taskSync", "environment", "resources", "recentWarnings"} <= set(
        payload.keys()
    )
    assert payload["resources"]["host"] == "node-diag"
    assert any("action=diagnostics.export" in rec.getMessage() for rec in caplog.records)
