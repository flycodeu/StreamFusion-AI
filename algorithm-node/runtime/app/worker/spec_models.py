"""Typed Pydantic v2 models for TaskSpec 2.1/2.2 fields and Worker stdio IPC."""

from __future__ import annotations

from typing import Any, Literal

from pydantic import BaseModel, ConfigDict, Field, field_validator


class ResolutionModel(BaseModel):
    model_config = ConfigDict(extra="ignore")

    width: int = Field(ge=160, le=7680)
    height: int = Field(ge=90, le=4320)


class PreviewConfigModel(BaseModel):
    model_config = ConfigDict(extra="ignore")

    annotatedMode: Literal["OFF", "ON_DEMAND", "ALWAYS"] = "OFF"
    rawEnabled: bool = False
    width: int = Field(default=1280, ge=160, le=7680)
    height: int = Field(default=720, ge=90, le=4320)
    outputFps: float = Field(default=10.0, ge=0.5, le=30.0)

    @field_validator("annotatedMode", mode="before")
    @classmethod
    def _coerce_mode(cls, val: object) -> str:
        raw = str(val or "OFF")
        return raw if raw in {"OFF", "ON_DEMAND", "ALWAYS"} else "OFF"


class EvidenceConfigModel(BaseModel):
    model_config = ConfigDict(extra="ignore")

    saveRawImage: bool = False
    saveAnnotatedImage: bool = True
    preRecordSeconds: int = Field(default=0, ge=0, le=300)
    postRecordSeconds: int = Field(default=0, ge=0, le=300)
    recordingAuthorized: bool = Field(default=False, strict=True)

    @field_validator("saveAnnotatedImage", mode="before")
    @classmethod
    def _require_annotated_image(cls, _value: object) -> bool:
        return True


class ScenarioBindingSpec(BaseModel):
    model_config = ConfigDict(extra="allow")

    taskScenarioId: str | None = None
    scenarioCode: str = ""
    modelCode: str | None = None
    parameterRevision: str | None = None
    inferFps: float = Field(default=1.0, gt=0, le=60, allow_inf_nan=False)
    trackFps: float = 1.0
    hitRule: str = "BOTTOM_CENTER"
    overlapFraction: float | None = None
    regions: list[dict[str, Any]] = Field(default_factory=list)
    params: dict[str, Any] = Field(default_factory=dict)
    evidence: EvidenceConfigModel = Field(default_factory=EvidenceConfigModel)

    def binding_id(self, index: int) -> str:
        return (self.taskScenarioId or "").strip() or f"bind-{index:02d}"

    @field_validator("inferFps", mode="before")
    @classmethod
    def _normalize_infer_fps(cls, val: object) -> object:
        return 1.0 if val is None else val

    @field_validator("trackFps", mode="before")
    @classmethod
    def _normalize_track_fps(cls, val: object) -> float:
        if val is None:
            return 1.0
        return max(0.0, min(120.0, float(val)))  # type: ignore[arg-type]

    @field_validator("evidence", mode="before")
    @classmethod
    def _coerce_evidence(cls, val: object) -> object:
        return {} if val is None else val

    @field_validator("regions", "params", mode="before")
    @classmethod
    def _coerce_collections(cls, val: object, info: Any) -> object:
        if val is None:
            return [] if info.field_name == "regions" else {}
        return val


class LocalSourceSpec(BaseModel):
    model_config = ConfigDict(extra="allow")

    loopPlayback: bool = False


class RuntimeBlockSpec(BaseModel):
    model_config = ConfigDict(extra="allow")

    preview: PreviewConfigModel = Field(default_factory=PreviewConfigModel)
    evidence: EvidenceConfigModel = Field(default_factory=EvidenceConfigModel)


class ParsedTaskSpec(BaseModel):
    """Unified typed view over TaskSpec 2.1 / 2.2 payloads inside Runtime."""

    model_config = ConfigDict(extra="allow")

    schemaVersion: str | None = None
    sourceOrigin: str | None = None
    scenarios: list[ScenarioBindingSpec] = Field(default_factory=list)
    defaultRegions: list[dict[str, Any]] = Field(default_factory=list)
    inferenceResolution: ResolutionModel | None = None
    localSource: LocalSourceSpec | None = None
    runtime: RuntimeBlockSpec = Field(default_factory=RuntimeBlockSpec)

    @field_validator("inferenceResolution", mode="before")
    @classmethod
    def _safe_resolution(cls, val: object) -> object:
        if not isinstance(val, dict):
            return None
        w, h = val.get("width"), val.get("height")
        if (
            not isinstance(w, int)
            or isinstance(w, bool)
            or not isinstance(h, int)
            or isinstance(h, bool)
            or not (160 <= w <= 7680)
            or not (90 <= h <= 4320)
        ):
            return None
        return val

    @field_validator("runtime", mode="before")
    @classmethod
    def _coerce_runtime(cls, val: object) -> object:
        return {} if not isinstance(val, dict) else val

    def preview_config(self) -> PreviewConfigModel:
        return self.runtime.preview


def parse_task_spec(raw: dict[str, Any]) -> ParsedTaskSpec:
    return ParsedTaskSpec.model_validate(raw)


class WorkerControlCommand(BaseModel):
    """Typed stdin command from supervisor to worker subprocess."""

    model_config = ConfigDict(extra="allow")

    type: Literal["stop", "windows", "preview"]
    requestId: str | None = None
    windows: list[dict[str, Any]] | None = None
    enabled: bool | None = None
    pushBaseUrl: str | None = None
    ffmpegBin: str | None = None
