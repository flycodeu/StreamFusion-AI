"""Keep Runtime capability collection bounded without affecting the local model catalog."""

import json
from unittest.mock import MagicMock, patch

import pytest

from app.config.settings import Settings
from app.nodes.runtime import collect, scenario_tracking


@pytest.fixture
def config() -> Settings:
    return Settings(
        _env_file=None,
        node_id="edge",
        platform_url="http://127.0.0.1:8080",
        platform_token="x" * 32,
        scenarios={"fire_detect": "standard-1"},
    )


def _response(raw: bytes) -> MagicMock:
    connection = MagicMock()
    response = connection.getresponse.return_value.__enter__.return_value
    response.status = 200
    response.read.side_effect = lambda n: raw[:n]
    return connection


@pytest.mark.django_db
@pytest.mark.parametrize(
    ("encoder", "host", "available"),
    [
        (True, "127.0.0.1", True),
        (True, "", False),
        (False, "127.0.0.1", False),
        ("true", "127.0.0.1", False),
    ],
)
def test_video_needs_encoder_and_upload_target(
    config: Settings, encoder: object, host: str, available: bool
) -> None:
    data = {"mode": "worker", "runningTasks": 0, "models": [], "alarmVideo": encoder}
    with patch("http.client.HTTPConnection", return_value=_response(json.dumps(data).encode())):
        _, caps = collect(config.model_copy(update={"s3_host": host}))
    assert caps.get("alarmVideo", False) is available


@pytest.mark.django_db
@pytest.mark.parametrize("legacy", [False, True])
def test_accepts_summary_or_legacy_inventory_up_to_limit(legacy: bool, config: Settings) -> None:
    model = {"code": "fire", "name": "Fire", "scenarios": ["fire_detect"]}
    data = {
        "mode": "worker",
        "runningTasks": 0,
        "models": [{**model, "labels": ["fire"], "version": "1"}] if legacy else [model],
        "scenarioRevisions": {"fire_detect": "standard-2", "helmet_missing": "standard-2"},
    }
    if not legacy:
        data["scenarioTracking"] = {"fire_detect": False, "helmet_missing": True, "stale": True}
    connection = _response(json.dumps(data).encode().ljust(32768))
    with patch("http.client.HTTPConnection", return_value=connection):
        scenes, caps = collect(config)
    assert caps["runtimeState"] == "ONLINE"
    assert caps["models"] == [model]
    assert scenes == {"fire_detect": "standard-1", "helmet_missing": "standard-2"}
    if legacy:
        assert "scenarioTracking" not in caps
    else:
        assert caps["scenarioTracking"] == {"fire_detect": False, "helmet_missing": True}
    connection.request.assert_called_once()
    assert connection.request.call_args.args[1] == "/capabilities"
    assert connection.request.call_args.args[3]["X-Runtime-Summary"] == "1"


def test_tracking_rejects_non_boolean_flags_without_discarding_valid_ones() -> None:
    raw = {"bad-key": True, "string": "false", "one": 1, "zero": 0, "ok": False}
    assert scenario_tracking(raw, raw) == {"ok": False}
    assert scenario_tracking([], ["ok"]) == {}
    many = {f"scene_{i}": True for i in range(257)}
    assert len(scenario_tracking(many, many)) == 256


@pytest.mark.parametrize(
    ("raw", "message"),
    [
        (b"{}".ljust(32769), "exceeds 32768 bytes"),
        (b"{}", "Invalid Runtime inventory"),
        (None, "inventory request failed"),
    ],
    ids=["oversized", "invalid", "timeout"],
)
def test_inventory_failures_have_distinct_reasons(
    raw: bytes | None, message: str, caplog: pytest.LogCaptureFixture, config: Settings
) -> None:
    connection = _response(raw or b"")
    if raw is None:
        connection.request.side_effect = TimeoutError
    with patch("http.client.HTTPConnection", return_value=connection):
        _, caps = collect(config)
    assert caps["runtimeState"] == "UNAVAILABLE"
    assert caps["models"] is None
    assert message in caplog.text and "nodeId=edge" in caplog.text
