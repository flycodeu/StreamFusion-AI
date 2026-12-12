"""Metadata-only three-state ScenarioPlugin contract and descriptor primitives."""

from __future__ import annotations

import json
from collections.abc import Callable, Mapping, Sequence
from dataclasses import dataclass, field
from typing import Any, Literal, Protocol, Self

from pydantic import BaseModel, ConfigDict, Field, JsonValue, model_validator

from app.inference.types import BoundingBox, Detection, DrawPrimitive, InferenceResult

Verdict = Literal["COMPLIANT", "VIOLATION", "UNDETERMINED", "RECOGNIZED"]


@dataclass(frozen=True, slots=True)
class TrackPoint:
    pts_sec: float
    cx: float
    cy: float


@dataclass(frozen=True, slots=True)
class TrackSnapshot:
    track_id: int
    label: str
    bbox: BoundingBox
    confidence: float
    history: tuple[TrackPoint, ...]
    vx: float = 0.0
    vy: float = 0.0


class BaseScenarioParams(BaseModel):
    """Common per-binding scenario thresholds; subclasses validate algorithm extras."""

    model_config = ConfigDict(extra="allow")

    confidence: float = Field(default=0.5, ge=0.05, le=0.99)
    holdSeconds: float = Field(default=2.0, ge=0.0, le=86400.0)
    cooldownSeconds: float = Field(default=60.0, ge=0.0, le=86400.0)


@dataclass(frozen=True)
class PluginInitContext:
    scenario_code: str
    expected_model_code: str
    runtime_defaults: Mapping[str, Any] = field(default_factory=dict)
    params: Mapping[str, Any] = field(default_factory=dict)


class SceneOutput(BaseModel):
    model_config = ConfigDict(strict=True, extra="forbid", allow_inf_nan=False, frozen=True)

    data: dict[str, JsonValue] = Field(min_length=1)
    schemaVersion: int = Field(default=1, ge=1, le=65535)

    @model_validator(mode="after")
    def check_contract(self) -> Self:
        self.to_wire()
        return self

    def to_wire(self) -> dict[str, Any]:
        # Check again at handover because a plugin can still mutate a nested list or object.
        if not self.data:
            raise ValueError("output.data cannot be empty")
        _check_data(self.data, 1)
        output = {"schemaVersion": self.schemaVersion, "data": self.data}
        encoded = json.dumps(output, ensure_ascii=False, separators=(",", ":"), allow_nan=False)
        if len(encoded.encode("utf-8")) > 8192:
            raise ValueError("structured output exceeds 8192 bytes")
        return output


def _check_data(value: JsonValue, depth: int) -> None:
    if depth > 8:
        raise ValueError("output.data exceeds 8 levels")
    if isinstance(value, (list, dict)):
        if len(value) > 64:
            raise ValueError("output.data collection exceeds 64 items")
        if isinstance(value, dict) and any(
            not isinstance(k, str) or not 1 <= len(k) <= 64 for k in value
        ):
            raise ValueError("output.data field names must contain 1 to 64 characters")
        for child in value.values() if isinstance(value, dict) else value:
            _check_data(child, depth + 1)
    elif value is not None and not isinstance(value, (str, int, float, bool)):
        raise ValueError("output.data must be JSON")


@dataclass(frozen=True)
class SubjectJudgment:
    subject_key: str
    verdict: Verdict
    reason_code: str
    confidence: float
    bbox: BoundingBox
    overlays: tuple[DrawPrimitive, ...] = ()
    identity_stable: bool = True
    detections: tuple[Detection, ...] = ()
    output: SceneOutput | None = None


@dataclass(frozen=True)
class EvaluationContext:
    """Pure metadata observation passed to plugins (no raw frame pixels)."""

    binding_id: str
    scenario_code: str
    source_session_id: str
    frame_index: int
    pts_sec: float
    frame_width: int
    frame_height: int
    inference: InferenceResult
    track_ids: Mapping[int, int]
    params: Mapping[str, Any]
    hit_rule: str
    overlap_fraction: float | None
    regions: Sequence[dict[str, Any]]
    tracks: Mapping[int, TrackSnapshot] = field(default_factory=dict)


class ScenarioPlugin(Protocol):
    scenario_code: str

    def evaluate(self, ctx: EvaluationContext) -> list[SubjectJudgment]: ...


@dataclass(frozen=True)
class SceneDescriptor:
    code: str
    display_name: str
    tracked_labels: frozenset[str]
    params_model: type[BaseScenarioParams]
    factory: Callable[[PluginInitContext], ScenarioPlugin]
    requires_subject_tracking: bool = False
