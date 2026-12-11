"""Metadata-only three-state ScenarioPlugin contract and descriptor primitives."""

from __future__ import annotations

from collections.abc import Callable, Mapping, Sequence
from dataclasses import dataclass, field
from typing import Any, Literal, Protocol

from pydantic import BaseModel, ConfigDict, Field, JsonValue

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


class SceneOutput(BaseModel):
    model_config = ConfigDict(strict=True, extra="forbid")

    data: dict[str, JsonValue] = Field(min_length=1)
    schemaVersion: int = Field(default=1, ge=1, le=65535)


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
