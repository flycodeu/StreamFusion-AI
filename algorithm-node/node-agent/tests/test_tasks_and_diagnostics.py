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
    tasks_url = reverse("api_tasks")
    assert client.get(tasks_url).status_code == 401

    inbox = TaskInbox()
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
    body = response.content.decode("utf-8")
    data = response.json()
    assert data["total"] == 1
    item = data["items"][0]
    assert item["taskId"] == "task-cam-01"
    assert item["taskName"] == item["taskId"]
    assert "helmet_missing" in item["scenario"]
    assert item["desiredState"] == "已接收（期望运行）"
    assert item["actualState"] == "PENDING_START"
    assert item["phase"] == "PENDING_START"
    assert "hidden-rtsp-pass" not in body


@pytest.mark.django_db
def test_platform_task_labels_follow_the_published_version(client) -> None:
    inbox = TaskInbox()
    task_id = "1234567890123456789"
    for version, name in enumerate(("  ", "一号机位烟火检测", "二号机位烟火检测"), start=1):
        spec = {
            "taskId": task_id,
            "taskName": name,
            "taskVersion": version,
            "scenarios": [
                {"scenarioCode": "fire_smoke", "scenarioName": "烟火检测"},
                {"scenarioCode": "legacy", "scenarioName": " "},
            ],
        }
        inbox.store("101", version, task_id, "inst-01", "a" * 64, json.dumps(spec).encode())
    client.force_login(NodeUser.objects.create_user("viewer", password="TestPass123"))
    items = client.get(reverse("api_tasks")).json()["items"]
    assert {row["version"]: row["taskName"] for row in items} == {
        1: task_id,
        2: "一号机位烟火检测",
        3: "二号机位烟火检测",
    }
    assert all(row["taskId"] == task_id and row["scenario"] == "烟火检测、legacy" for row in items)


@pytest.mark.django_db
def test_diagnostics_export_download_and_redaction(
    client, settings, tmp_path: Path, monkeypatch: pytest.MonkeyPatch, caplog
) -> None:
    from django.db import OperationalError

    export_url = reverse("api_diagnostics_export")
    assert client.get(export_url).status_code == 401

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
