import http.client
import json
import logging
import re
from collections.abc import Iterable
from contextlib import closing
from datetime import UTC, datetime
from time import monotonic_ns
from typing import Any

from pydantic import BaseModel, Field, field_validator

from app.config.settings import Settings
from app.resources.admission import evaluate_admission_status, extract_resources
from app.resources.instance import sampler
from app.tasks.capacity import node_capacity

SCENARIO_RE = re.compile(r"^[a-z][a-z0-9_]{0,63}$")
ALLOWED_SCENARIO_REVISIONS = frozenset({"standard-1", "standard-2", "none-1"})
LOG = logging.getLogger("streamfusion.nodes.runtime")
MAX_INVENTORY_BYTES = 32768
MAX_SCENARIOS = 256


class InventoryTooLarge(ValueError):
    pass


class Model(BaseModel):
    code: str = Field(pattern=r"^[a-zA-Z0-9_.-]{1,64}$")
    name: str = Field(min_length=1, max_length=96)
    scenarios: list[str] = Field(max_length=64)

    @field_validator("name")
    @classmethod
    def nonblank_name(cls, value: str) -> str:
        stripped = value.strip()
        if not stripped:
            raise ValueError("model name must not be blank")
        return stripped

    @field_validator("scenarios")
    @classmethod
    def valid_unique_scenarios(cls, values: list[str]) -> list[str]:
        seen: set[str] = set()
        result: list[str] = []
        for code in values:
            if not SCENARIO_RE.fullmatch(code):
                raise ValueError(f"invalid scenario code: {code}")
            if code in seen:
                raise ValueError(f"duplicate scenario code: {code}")
            seen.add(code)
            result.append(code)
        return result


class Inventory(BaseModel):
    models: list[Model] = Field(max_length=64)
    runningTasks: int = Field(ge=0)
    scenarioRevisions: dict[str, Any] = Field(default_factory=dict)
    scenarioTracking: object = None
    alarmVideo: object = None
    maxTasks: int | None = Field(default=None, ge=1, le=10000)
    availableSlots: int | None = Field(default=None, ge=0)
    mode: str | None = Field(default=None, max_length=32)

    @field_validator("models")
    @classmethod
    def unique_model_codes(cls, values: list[Model]) -> list[Model]:
        seen: set[str] = set()
        for model in values:
            if model.code in seen:
                raise ValueError(f"duplicate model code: {model.code}")
            seen.add(model.code)
        return values


def _request(settings: Settings, path: str) -> bytes:
    headers = {"Accept": "application/json"}
    if path == "/capabilities":
        headers["X-Runtime-Summary"] = "1"
    if settings.runtime_token is not None:
        headers["X-Runtime-Token"] = settings.runtime_token.get_secret_value()
    with closing(http.client.HTTPConnection("127.0.0.1", settings.runtime_port, timeout=2)) as conn:
        conn.request("GET", path, None, headers)
        with conn.getresponse() as response:
            if response.status != 200:
                raise http.client.HTTPException(f"HTTP {response.status}")
            data = response.read(MAX_INVENTORY_BYTES + 1)
            if len(data) > MAX_INVENTORY_BYTES:
                raise InventoryTooLarge("Runtime response exceeds inventory limit")
            return data


def _declared_scenarios(settings: Settings, info: Inventory | None) -> dict[str, str]:
    merged: dict[str, str] = dict(settings.scenarios)
    if info:
        for code, revision in info.scenarioRevisions.items():
            if len(merged) >= MAX_SCENARIOS:
                break
            if (
                SCENARIO_RE.fullmatch(code)
                and isinstance(revision, str)
                and revision in ALLOWED_SCENARIO_REVISIONS
            ):
                merged.setdefault(code, revision)
    return merged


def scenario_tracking(raw: object, codes: Iterable[str]) -> dict[str, bool]:
    """Keep explicit false distinct from an unavailable or malformed plugin declaration."""
    if not isinstance(raw, dict):
        return {}
    flags: dict[str, bool] = {}
    for code in codes:
        value = raw.get(code)
        if isinstance(value, bool) and SCENARIO_RE.fullmatch(code):
            flags[code] = value
            if len(flags) == MAX_SCENARIOS:
                break
    return flags


def _read_runtime_mode(settings: Settings, fallback: str | None) -> str | None:
    if fallback:
        return fallback[:32]
    try:
        raw = _request(settings, "/health")
        parsed = json.loads(raw)
        mode = parsed.get("mode") if isinstance(parsed, dict) else None
        return str(mode)[:32] if isinstance(mode, str) and mode else None
    except (OSError, http.client.HTTPException, ValueError):
        return None


def collect(settings: Settings) -> tuple[dict[str, str], dict[str, object]]:
    base: dict[str, object] = {
        "sequence": monotonic_ns(),
        "sampledAt": datetime.now(UTC).isoformat().replace("+00:00", "Z"),
    }
    sample = sampler.latest_snapshot()
    resources = extract_resources(sample)
    try:
        info = Inventory.model_validate_json(_request(settings, "/capabilities"))
    except (OSError, http.client.HTTPException, ValueError) as exc:
        # Keep the existing unavailable state on the wire, but distinguish local causes.
        if isinstance(exc, InventoryTooLarge):
            LOG.warning(
                "Runtime inventory exceeds %d bytes nodeId=%s",
                MAX_INVENTORY_BYTES,
                settings.node_id,
            )
        elif isinstance(exc, ValueError):
            LOG.warning("Invalid Runtime inventory nodeId=%s", settings.node_id)
        else:
            LOG.warning(
                "Runtime inventory request failed nodeId=%s error=%s",
                settings.node_id,
                type(exc).__name__,
            )
        return _declared_scenarios(settings, None), {
            **base,
            "runtimeState": "UNAVAILABLE",
            "runtimeMode": None,
            "admissionStatus": "UNAVAILABLE",
            "maxTasks": settings.max_tasks,
            "models": None,
            "runningTasks": None,
            "resources": resources,
        }
    capacity = node_capacity(info.model_dump(), settings.max_tasks)
    active_count = capacity["occupied"]
    max_tasks = capacity["maxTasks"]
    scenarios = _declared_scenarios(settings, info)
    tracking = scenario_tracking(info.scenarioTracking, scenarios)
    if tracking:
        base["scenarioTracking"] = tracking
    if info.alarmVideo is True and settings.s3_host:
        base["alarmVideo"] = True
    return scenarios, {
        **base,
        "runtimeState": "ONLINE",
        "runtimeMode": _read_runtime_mode(settings, info.mode),
        "admissionStatus": "SATURATED"
        if active_count is None or capacity["availableSlots"] == 0
        else evaluate_admission_status(
            settings,
            runtime_online=True,
            resources=resources,
            active_tasks=active_count,
            max_tasks=max_tasks,
            sample=sample,
        ),
        "maxTasks": max_tasks,
        "models": [m.model_dump() for m in info.models],
        "runningTasks": info.runningTasks,
        "resources": resources,
    }
