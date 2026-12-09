"""Validate public contracts offline, including invalid version/time/unknown fields."""

import copy
import json
from pathlib import Path

import pytest
from jsonschema import Draft202012Validator, FormatChecker

ROOT = Path(__file__).resolve().parents[1]
NAMES = [
    "node-result-batch-v2",
    "task-spec",
    "task-spec-v2",
    "task-spec-v2.1",
    "task-spec-v2.2",
    "task-admission",
    "runtime-event",
    "agent-sync-request",
    "agent-sync-response",
    "agent-sync-response-v1.1",
]


@pytest.mark.parametrize("name", NAMES)
def test_examples_match_versioned_schema(name: str) -> None:
    schema = json.loads((ROOT / "schemas" / f"{name}.schema.json").read_text(encoding="utf-8"))
    example = json.loads((ROOT / "examples" / f"{name}.example.json").read_text(encoding="utf-8"))
    Draft202012Validator.check_schema(schema)
    validator = Draft202012Validator(schema, format_checker=FormatChecker())
    validator.validate(example)
    for field, value in [("schemaVersion", "unknown"), ("unexpectedField", True)]:
        invalid = copy.deepcopy(example)
        invalid[field] = value
        assert not validator.is_valid(invalid)
    for field in schema["required"]:
        invalid = copy.deepcopy(example)
        del invalid[field]
        assert not validator.is_valid(invalid)
    for field, definition in schema["properties"].items():
        if definition.get("format") == "date-time":
            invalid = copy.deepcopy(example)
            invalid[field] = "not-a-time"
            assert not validator.is_valid(invalid)


def load_contract(folder: str, filename: str) -> dict:
    return json.loads((ROOT / folder / f"{filename}.json").read_text(encoding="utf-8"))


def test_node_capability_distinguishes_empty_and_unavailable():
    schema = load_contract("schemas", "node-capability.schema")
    Draft202012Validator.check_schema(schema)
    validator = Draft202012Validator(schema, format_checker=FormatChecker())
    sample = load_contract("examples", "node-capability.example")
    validator.validate(sample)
    validator.validate({**sample, "models": []})
    offline = {**sample, "runtimeState": "UNAVAILABLE", "models": None, "runningTasks": None}
    validator.validate(offline)
    assert not validator.is_valid({**offline, "runningTasks": 0})
    assert not validator.is_valid({**sample, "models": None})
    assert not validator.is_valid({**sample, "simulatedTasks": 0})
    bad_model = copy.deepcopy(sample)
    bad_model["models"][0]["simulated"] = True
    assert not validator.is_valid(bad_model)
    # Legacy minimal payload (without optional resources/admissionStatus/maxTasks/runtimeMode)
    # stays valid.
    minimal = {
        "sequence": 2,
        "sampledAt": "2026-12-06T00:00:00Z",
        "runtimeState": "ONLINE",
        "models": [],
        "runningTasks": 0,
    }
    validator.validate(minimal)
    assert not validator.is_valid({**sample, "admissionStatus": "INVALID"})
    bad_res = copy.deepcopy(sample)
    bad_res["resources"]["cpuPercent"] = 150
    assert not validator.is_valid(bad_res)


def test_code_and_artifact_tasks_remain_distinct() -> None:
    legacy = Draft202012Validator(load_contract("schemas", "task-spec.schema"))
    current = Draft202012Validator(load_contract("schemas", "task-spec-v2.schema"))
    task = load_contract("examples", "task-spec-v2.example")
    old = load_contract("examples", "task-spec.example")
    assert not legacy.is_valid(task)
    assert not current.is_valid(old)
    binding = task["scenarios"][0]
    for field in ("model", "plugin", "scenarioReleaseVersion"):
        binding[field] = old["scenarios"][0][field]
        assert not current.is_valid(task)
        del binding[field]
    binding["params"]["modelVersionId"] = "ignored-override"
    assert not current.is_valid(task)
    binding["params"].clear()
    for code in ("", "Helmet", "helmet missing", "a" * 65):
        binding["scenarioCode"] = code
        assert not current.is_valid(task)


def test_assignment_receipts_and_event_match_the_dispatched_binding() -> None:
    task = load_contract("examples", "task-spec-v2.example")
    binding = task["scenarios"][0]
    event = load_contract("examples", "runtime-event.example")
    assert event["taskId"] == task["taskId"]
    assert event["assignmentEpoch"] == task["assignmentEpoch"]
    assert event["taskScenarioId"] == binding["taskScenarioId"]
    assert event["scenarioCode"] == binding["scenarioCode"]
    validator = Draft202012Validator(load_contract("schemas", "task-admission.schema"))
    accepted = load_contract("examples", "task-admission.example")
    rejected = load_contract("examples", "task-admission-rejected.example")
    for receipt in (accepted, rejected):
        validator.validate(receipt)
        for key in ("taskId", "taskVersion", "assignmentId", "assignmentEpoch"):
            assert receipt[key] == task[key]
    issue = rejected["issues"][0]
    assert (issue["taskScenarioId"], issue["scenarioCode"]) == (
        binding["taskScenarioId"],
        binding["scenarioCode"],
    )
    assert not validator.is_valid(dict(accepted, issues=[issue]))
    assert not validator.is_valid(dict(rejected, issues=[]))


def test_task_spec_v2_1_inference_resolution() -> None:
    validator = Draft202012Validator(load_contract("schemas", "task-spec-v2.1.schema"))
    task = load_contract("examples", "task-spec-v2.1.example")
    validator.validate(task)

    original = copy.deepcopy(task)
    original["inferenceResolution"] = None
    validator.validate(original)

    invalid_legacy = copy.deepcopy(task)
    del invalid_legacy["inferenceResolution"]
    invalid_legacy["inferenceMaxSide"] = 1280
    assert not validator.is_valid(invalid_legacy)

    invalid_bounds = copy.deepcopy(task)
    invalid_bounds["inferenceResolution"] = {"width": 100, "height": 720}
    assert not validator.is_valid(invalid_bounds)


def test_task_spec_v2_2_source_origin_symmetry() -> None:
    validator = Draft202012Validator(
        load_contract("schemas", "task-spec-v2.2.schema"), format_checker=FormatChecker()
    )
    platform_task = load_contract("examples", "task-spec-v2.2.example")
    local_task = load_contract("examples", "task-spec-v2.2-local.example")
    validator.validate(platform_task)
    validator.validate(local_task)

    rtsp_task = copy.deepcopy(local_task)
    rtsp_task["sourceOrigin"] = "LOCAL_RTSP"
    rtsp_task["localSource"]["loopPlayback"] = False
    validator.validate(rtsp_task)

    # Mismatched origin vs camera/localSource must fail.
    bad_platform = copy.deepcopy(platform_task)
    bad_platform["localSource"] = copy.deepcopy(local_task["localSource"])
    assert not validator.is_valid(bad_platform)

    bad_local = copy.deepcopy(local_task)
    bad_local["camera"] = copy.deepcopy(platform_task["camera"])
    assert not validator.is_valid(bad_local)

    # Raw filesystem paths must not leak into streamRef.
    bad_ref = copy.deepcopy(local_task)
    bad_ref["localSource"]["streamRef"] = r"D:\videos\sample.mp4"
    assert not validator.is_valid(bad_ref)

    # scenarios[].modelCode can be null or omitted on either origin.
    null_model = copy.deepcopy(local_task)
    null_model["scenarios"][0]["modelCode"] = None
    validator.validate(null_model)


def test_node_registration_requires_task_spec_2_2() -> None:
    schema = load_contract("schemas", "node-task-requests.schema")
    Draft202012Validator.check_schema(schema)
    validator = Draft202012Validator(schema, format_checker=FormatChecker())
    base = {
        "name": "Edge-01",
        "instanceId": "11111111-1111-4111-8111-111111111111",
        "scenarios": {"helmet_missing": "standard-2"},
    }
    validator.validate({**base, "taskSpecVersions": ["2.2"]})
    validator.validate({**base, "taskSpecVersions": ["2.1", "2.2"]})
    assert not validator.is_valid({**base, "taskSpecVersions": ["2.1"]})
    assert not validator.is_valid({**base, "taskSpecVersions": []})
