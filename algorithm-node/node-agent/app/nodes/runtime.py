import http.client
import json
import re
from contextlib import closing
from datetime import UTC, datetime
from time import monotonic_ns
from typing import Any

from pydantic import BaseModel, Field, field_validator

from app.config.settings import Settings
from app.resources.admission import evaluate_admission_status, extract_resources
from app.resources.instance import sampler
from app.tasks.inbox.repository import TaskInbox

SCENARIO_RE = re.compile(r"^[a-z][a-z0-9_]{0,63}$")
ALLOWED_SCENARIO_REVISIONS = frozenset({"standard-1", "standard-2", "none-1"})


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
    if settings.runtime_token is not None:
        headers["X-Runtime-Token"] = settings.runtime_token.get_secret_value()
    with closing(http.client.HTTPConnection("127.0.0.1", settings.runtime_port, timeout=2)) as conn:
        conn.request("GET", path, None, headers)
        with conn.getresponse() as response:
            data = response.read(32769)
            if response.status != 200 or len(data) > 32768:
                raise ValueError("Runtime response invalid")
            return data


def _declared_scenarios(settings: Settings, info: Inventory | None) -> dict[str, str]:
    merged: dict[str, str] = dict(settings.scenarios)
    if info:
        for code, revision in info.scenarioRevisions.items():
            if len(merged) >= 256:
                break
            if (
                SCENARIO_RE.fullmatch(code)
                and isinstance(revision, str)
                and revision in ALLOWED_SCENARIO_REVISIONS
            ):
                merged.setdefault(code, revision)
    return merged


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
    except (OSError, http.client.HTTPException, ValueError):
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
    inbox_count = TaskInbox().count_configs()
    active_count = max(info.runningTasks, inbox_count)
    limits = [limit for limit in (settings.max_tasks, info.maxTasks) if limit is not None]
    max_tasks = min(limits) if limits else None
    return _declared_scenarios(settings, info), {
        **base,
        "runtimeState": "ONLINE",
        "runtimeMode": _read_runtime_mode(settings, info.mode),
        "admissionStatus": "SATURATED"
        if info.availableSlots == 0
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
