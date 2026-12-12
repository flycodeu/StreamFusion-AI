"""Run the same wire data in both independent Node Python environments."""

import json
from pathlib import Path
from typing import Any

import pytest

CASES = Path(__file__).resolve().parents[2] / "contracts/tests/fixtures/result-output.json"


def validate(output: dict[str, Any]) -> dict[str, Any]:
    if Path.cwd().name == "node-agent":
        from app.event_records.result_output import validate_output

        validate_output(output)
        return output

    from app.scenes.base import SceneOutput

    return SceneOutput.model_validate(output).to_wire()


@pytest.mark.parametrize("sample", json.loads(CASES.read_bytes()), ids=lambda row: row["name"])
def test_shared_result_output(sample: dict[str, Any]) -> None:
    output = sample["output"]
    if sample["valid"]:
        assert validate(output) == output
    else:
        with pytest.raises(ValueError):
            validate(output)


def test_utf8_budget_includes_the_version_and_all_field_names() -> None:
    data = {"value": "中" * 2700}
    output = {"schemaVersion": 1, "data": data}
    size = len(json.dumps(output, ensure_ascii=False, separators=(",", ":")).encode())
    data["value"] += "X" * (8192 - size)
    assert validate(output) == output
    data["value"] += "x"
    with pytest.raises(ValueError):
        validate(output)


@pytest.mark.parametrize("bad", [float("inf"), float("nan"), object(), {1: 2}])
def test_rejects_non_json_values(bad: object) -> None:
    with pytest.raises(ValueError):
        validate({"schemaVersion": 1, "data": {"nested": [bad]}})
