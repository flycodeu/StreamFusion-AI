import hashlib
import json
from pathlib import Path
from unittest.mock import Mock

import pytest
from django.db import connection
from django.urls import reverse

from app.accounts.models import NodeUser
from app.config.settings import Settings
from app.nodes import sources
from app.platform.task_sync.assignments import receive_assignment
from app.platform.task_sync.models import Assignment
from app.platform.transport.client import PlatformClient
from app.tasks import history as history_mod
from app.tasks.history import HistoryConflict
from app.tasks.inbox.repository import TaskInbox

EXAMPLE = Path(__file__).resolve().parents[3] / "contracts/examples/task-spec-v2.1.example.json"


@pytest.mark.django_db
def test_task_admission_stores_accepted_and_rejects_unsupported_scenario():
    client = Mock(spec=PlatformClient)
    client.settings = Mock(scenarios={"helmet_missing": "standard-1"})
    client.instance = "first"
    inbox = TaskInbox("platform")
    inbox.initialize(client.instance)
    spec = json.loads(EXAMPLE.read_bytes())

    unsupported = {
        **spec,
        "scenarios": [{**spec["scenarios"][0], "scenarioCode": "fire_smoke"}],
    }
    raw_bad = json.dumps(unsupported).encode()
    item_bad = Assignment.model_validate(
        {**unsupported, "state": "PENDING_SYNC", "sha256": hashlib.sha256(raw_bad).hexdigest()}
    )
    client.request.return_value = raw_bad
    receive_assignment(client, inbox, item_bad)
    client.report.assert_called_with(item_bad, "REJECTED", "UNSUPPORTED_SCENARIO")

    raw_ok = EXAMPLE.read_bytes()
    item_ok = Assignment.model_validate(
        {**spec, "state": "PENDING_SYNC", "sha256": hashlib.sha256(raw_ok).hexdigest()}
    )
    client.request.return_value = raw_ok
    receive_assignment(client, inbox, item_ok)
    client.report.assert_called_with(item_ok, "ACCEPTED")
    assert inbox.digest(item_ok.assignmentId, item_ok.taskVersion) == item_ok.sha256


@pytest.mark.django_db
def test_http_source_history_replay_stop_and_console_pages(client, settings, tmp_path):
    assert {"platform_source", "task_config", "task_run", "task_history"} <= set(
        connection.introspection.table_names()
    )
    node = Settings(
        _env_file=None,
        work_dir=tmp_path,
        platform_url="http://127.0.0.1:8080/p/",
        node_id="edge",
        platform_token="x" * 32,
        scenarios={"helmet_missing": "standard-1"},
    )
    settings.NODE = node
    sources.connected(node)
    sources.synced(node)
    source = sources.source_key(node)
    inbox = TaskInbox(source)
    inbox.initialize("first")
    api = Mock(spec=PlatformClient)
    api.settings = node
    api.instance = "first"
    raw = EXAMPLE.read_bytes()
    api.request.return_value = raw
    item = Assignment.model_validate(
        {**json.loads(raw), "state": "PENDING_SYNC", "sha256": hashlib.sha256(raw).hexdigest()}
    )
    receive_assignment(api, inbox, item)
    receive_assignment(api, inbox, item)

    stale_stop = item.model_copy(update={"desiredState": "STOPPED", "assignmentEpoch": 2})
    receive_assignment(api, inbox, stale_stop)
    assert inbox.digest(item.assignmentId, item.taskVersion) == item.sha256
    receive_assignment(api, inbox, item.model_copy(update={"desiredState": "STOPPED"}))
    inbox.initialize("second")
    assert inbox.digest(item.assignmentId, item.taskVersion) is None
    assert [c.args[1] for c in api.report.call_args_list] == ["ACCEPTED", "ACCEPTED", "STOPPED"]

    assert client.get(reverse("api_node_registry")).status_code == 401
    NodeUser.objects.create_user("read", password="ViewPass123")
    assert client.login(username="read", password="ViewPass123")

    registry_res = client.get(reverse("api_node_registry"))
    assert registry_res.status_code == 200
    registry_text = registry_res.content.decode("utf-8")
    registry_data = registry_res.json()
    assert registry_data["node"]["platform"] == "http://127.0.0.1:8080/p"
    assert "模拟" not in registry_text

    history_res = client.get(reverse("api_node_history"))
    assert history_res.status_code == 200
    history_text = history_res.content.decode("utf-8")
    history_data = history_res.json()
    assert any(row["state"] == "STOPPED" and row["stoppedAt"] for row in history_data["items"])
    first_item = history_data["items"][0]
    assert first_item["taskName"] == "东门-未戴安全帽"
    assert first_item["deviceName"] == "东门设备"
    assert first_item["cameraName"] == "东门"
    assert first_item["streamUsage"] == "SUB"
    assert first_item["runMode"] == "SHADOW"
    assert first_item["sourceResolution"] == {"width": 1280, "height": 720}
    assert first_item["inferenceResolution"] == {"width": 1280, "height": 720}
    assert first_item["scenarioNames"] == ["未戴安全帽"]
    assert "(UTC)" not in history_text
    assert "模拟" not in history_text

    url = reverse("api_node_history_spec", args=[source, item.assignmentId, item.taskVersion])
    assert json.loads(client.get(url).content) == json.loads(raw)
    assert (
        client.get(
            reverse("api_node_history_spec", args=["wrong", item.assignmentId, item.taskVersion])
        ).status_code
        == 404
    )


@pytest.mark.django_db
def test_inbox_persists_long_term_task_history_and_atomic_conflict():
    inbox = TaskInbox("src-a")
    inbox.initialize("inst-1")

    for idx in range(5):
        raw = json.dumps({"assignmentEpoch": idx + 1, "taskId": f"t-{idx}"}).encode("utf-8")
        digest = hashlib.sha256(raw).hexdigest()
        inbox.store(f"assign-{idx}", 1, f"t-{idx}", "inst-1", digest, raw)
        if idx < 4:
            inbox.discard(f"assign-{idx}", 1)

    assert inbox.count_configs() == 1
    rows = history_mod.TaskHistory("src-a").page(1)
    assert len(rows) == 5
    assert any(r["assignment_id"] == "assign-4" and r["state"] == "RECEIVED" for r in rows)

    conflict_raw = json.dumps({"assignmentEpoch": 1, "taskId": "t-0", "extra": True}).encode(
        "utf-8"
    )
    with pytest.raises(HistoryConflict):
        inbox.store(
            "assign-0",
            1,
            "t-0",
            "inst-1",
            hashlib.sha256(conflict_raw).hexdigest(),
            conflict_raw,
        )
    assert inbox.count_configs() == 1


@pytest.mark.django_db
def test_history_api_extracts_reference_frame_and_handles_invalid_spec(client, settings, tmp_path):
    settings.NODE = Settings(_env_file=None, work_dir=tmp_path)
    NodeUser.objects.create_user("viewer", password="ViewPass123")
    assert client.login(username="viewer", password="ViewPass123")

    from datetime import UTC, datetime

    from app.tasks.models import TaskHistoryRecord

    spec_with_ref = {
        "taskName": "测试火焰视频-火焰检测",
        "runMode": "PRODUCTION",
        "camera": {
            "deviceName": "测试火焰视频",
            "cameraName": "测试火焰视频",
            "streamUsage": "UNKNOWN",
            "sourceResolution": None,
            "referenceFrame": {"width": 1280, "height": 800},
        },
        "inferenceResolution": None,
        "scenarios": [
            {"scenarioCode": "fire_detect", "scenarioName": "火焰检测"},
            {"scenarioCode": "smoke_detect"},
        ],
    }
    TaskHistoryRecord.objects.create(
        source="src-ref",
        assignment_id="a-ref",
        version=1,
        task_id="t-ref",
        epoch=1,
        digest="a" * 64,
        spec=json.dumps(spec_with_ref, ensure_ascii=False),
        received_at=datetime(2026, 12, 10, 5, 30, 0, tzinfo=UTC),
        state="RECEIVED",
    )
    TaskHistoryRecord.objects.create(
        source="src-bad",
        assignment_id="a-bad",
        version=1,
        task_id="t-bad",
        epoch=1,
        digest="b" * 64,
        spec="{not-valid-json",
        received_at=datetime(2026, 12, 10, 5, 29, 0, tzinfo=UTC),
        state="STOPPED",
        stopped_at=datetime(2026, 12, 10, 5, 31, 0, tzinfo=UTC),
    )

    res = client.get(reverse("api_node_history"))
    assert res.status_code == 200
    items = {row["taskId"]: row for row in res.json()["items"]}

    ref_row = items["t-ref"]
    assert ref_row["deviceName"] == "测试火焰视频"
    assert ref_row["streamUsage"] is None
    assert ref_row["sourceResolution"] is None
    assert ref_row["referenceResolution"] == {"width": 1280, "height": 800}
    assert ref_row["scenarioNames"] == ["火焰检测", "smoke_detect"]

    bad_row = items["t-bad"]
    assert bad_row["deviceName"] is None
    assert bad_row["sourceResolution"] is None
    assert bad_row["scenarioNames"] == []
