import hashlib
import json
import sqlite3
from contextlib import closing
from pathlib import Path
from unittest.mock import Mock

import pytest
from jsonschema import Draft202012Validator

from app.platform.task_sync.assignments import receive_assignment
from app.platform.task_sync.models import Assignment
from app.platform.transport.client import PlatformClient
from app.tasks.inbox.repository import TaskInbox

CONTRACTS = Path(__file__).resolve().parents[3] / "contracts"
EXAMPLE = CONTRACTS / "examples/task-spec-v2.1.example.json"
SCHEMA = Draft202012Validator(
    json.loads((CONTRACTS / "schemas/task-spec-v2.1.schema.json").read_bytes())
)


@pytest.mark.parametrize(
    ("change", "expected", "reason"),
    [
        ("complete", "ACCEPTED", None),
        ("original-resolution", "ACCEPTED", None),
        ("legacy-none", "ACCEPTED", None),
        ("extensions", "ACCEPTED", None),
        ("extensions-invalid", "REJECTED", "INVALID_SPEC"),
        ("missing-confidence", "REJECTED", "INVALID_SPEC"),
        ("missing-hold", "REJECTED", "INVALID_SPEC"),
        ("invalid-cooldown", "REJECTED", "INVALID_SPEC"),
        ("missing-height", "REJECTED", "INVALID_SPEC"),
        ("unsupported", "REJECTED", "UNSUPPORTED_SCENARIO"),
    ],
)
def test_task_inbox(tmp_path: Path, change: str, expected: str, reason: str | None) -> None:
    spec = json.loads(EXAMPLE.read_bytes())
    scene = spec["scenarios"][0]
    if change.startswith("extensions"):
        scene.update(parameterRevision="standard-2")
        scene["params"].update(minHeight=0, reflect=False, category="small")
        if change == "extensions-invalid":
            scene["params"]["minHeight"] = [0]
    elif change == "missing-confidence":
        del scene["params"]["confidence"]
    elif change == "missing-hold":
        del scene["params"]["holdSeconds"]
    elif change == "invalid-cooldown":
        scene["params"]["cooldownSeconds"] = True
    elif change == "missing-height":
        del spec["inferenceResolution"]["height"]
    elif change == "original-resolution":
        spec["inferenceResolution"] = None
    elif change == "legacy-none":
        scene.update(parameterRevision="none-1", params={})
    assert SCHEMA.is_valid(spec) == (reason != "INVALID_SPEC")
    raw = json.dumps(spec, ensure_ascii=False).encode()
    item = Assignment.model_validate(
        {**spec, "state": "PENDING_SYNC", "sha256": hashlib.sha256(raw).hexdigest()}
    )
    client = Mock(spec=PlatformClient)
    client.instance = "instance"
    client.settings = Mock()
    client.settings.scenarios = (
        {} if change == "unsupported" else {scene["scenarioCode"]: scene["parameterRevision"]}
    )
    client.request.return_value = raw
    inbox = TaskInbox(tmp_path / "inbox.sqlite3")
    inbox.initialize(client.instance)
    receive_assignment(client, inbox, item)
    with closing(sqlite3.connect(inbox.path)) as db:
        rows = db.execute("SELECT spec FROM task_config").fetchall()
    if reason is None:
        client.report.assert_called_once_with(item, expected)
        assert rows == [(raw,)]
        receive_assignment(client, inbox, item)
        client.request.assert_called_once()
    else:
        client.report.assert_called_once_with(item, expected, reason)
        assert rows == []


def test_failed_receipt_replays_committed_digest_without_rejection(tmp_path: Path) -> None:
    from unittest.mock import call

    from app.platform.transport.client import ResponseTooLarge

    raw = EXAMPLE.read_bytes()
    spec = json.loads(raw)
    item = Assignment.model_validate(
        {**spec, "state": "PENDING_SYNC", "sha256": hashlib.sha256(raw).hexdigest()}
    )
    client = Mock(spec=PlatformClient)
    client.instance = "first"
    client.settings = Mock(scenarios={"helmet_missing": "standard-2"})
    client.request.return_value = raw
    client.report.side_effect = [ResponseTooLarge("bad receipt response"), None]
    inbox = TaskInbox(tmp_path / "inbox.sqlite3")
    inbox.initialize("first")

    with pytest.raises(ResponseTooLarge):
        receive_assignment(client, inbox, item)
    assert inbox.digest(item.assignmentId, item.taskVersion) == item.sha256
    receive_assignment(client, inbox, item)
    assert client.report.call_args_list == [call(item, "ACCEPTED"), call(item, "ACCEPTED")]
    client.request.assert_called_once()

    client.report.side_effect = None
    stopped = item.model_copy(update={"desiredState": "STOPPED"})
    receive_assignment(client, inbox, stopped)
    assert inbox.digest(item.assignmentId, item.taskVersion) is None
    client.report.assert_called_with(stopped, "STOPPED")

    client.request.side_effect = ResponseTooLarge("bad spec")
    receive_assignment(client, inbox, item)
    client.report.assert_called_with(item, "REJECTED", "INVALID_SPEC")
