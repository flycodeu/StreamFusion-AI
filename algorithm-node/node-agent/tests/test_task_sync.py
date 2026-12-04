import hashlib
import json
import sqlite3
from contextlib import closing
from pathlib import Path
from unittest.mock import Mock

import pytest
from jsonschema import Draft202012Validator

from app.task_sync import Assignment, PlatformClient, TaskInbox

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
    inbox.receive(client, item)
    with closing(sqlite3.connect(inbox.path)) as db:
        rows = db.execute("SELECT spec FROM task_config").fetchall()
    if reason is None:
        client.report.assert_called_once_with(item, expected)
        assert rows == [(raw,)]
        inbox.receive(client, item)
        client.request.assert_called_once()
    else:
        client.report.assert_called_once_with(item, expected, reason)
        assert rows == []
