import math
import re
from typing import Literal

from pydantic import BaseModel, ConfigDict, Field, model_validator


class Assignment(BaseModel):
    assignmentId: str = Field(pattern=r"^[1-9][0-9]{0,18}$")
    taskId: str = Field(pattern=r"^[1-9][0-9]{0,18}$")
    taskVersion: int = Field(gt=0)
    assignmentEpoch: int = Field(gt=0)
    desiredState: Literal["RUNNING", "STOPPED"]
    state: str
    sha256: str = Field(pattern=r"^[a-f0-9]{64}$")
    runId: str | None = None

    @property
    def address(self) -> str:
        return f"/assignments/{self.assignmentId}/versions/{self.taskVersion}"


class Inventory(BaseModel):
    schemaVersion: Literal["1.1"]
    assignmentRevision: int = Field(ge=0)
    assignments: list[Assignment] = Field(max_length=100)
    hasMore: bool


class InferenceResolution(BaseModel):
    model_config = ConfigDict(strict=True, extra="forbid")

    width: int = Field(ge=160, le=7680)
    height: int = Field(ge=90, le=4320)


class StandardParameters(BaseModel):
    model_config = ConfigDict(strict=True, extra="forbid")

    confidence: float = Field(ge=0.05, le=0.99)
    holdSeconds: int = Field(ge=0, le=86400)
    cooldownSeconds: int = Field(ge=0, le=86400)


class ScenarioSettings(BaseModel):
    model_config = ConfigDict(strict=True)

    scenarioCode: str
    modelCode: str | None = None
    parameterRevision: Literal["standard-1", "standard-2", "none-1", "mock-1"]
    params: dict[str, object]
    hitRule: Literal["CENTER", "BOTTOM_CENTER", "OVERLAP"]
    overlapFraction: float | None = Field(ge=0.0001, le=1)

    @model_validator(mode="after")
    def validate_parameters(self) -> "ScenarioSettings":
        if self.parameterRevision == "none-1":
            if self.params:
                raise ValueError("none-1 requires empty params")
        elif self.parameterRevision == "standard-2":
            base = StandardParameters.model_fields
            StandardParameters.model_validate({k: v for k, v in self.params.items() if k in base})
            extra = {k: v for k, v in self.params.items() if k not in base}
            if len(extra) > 32 or any(
                not re.fullmatch(r"[a-z][A-Za-z0-9_]{0,63}", k)
                or k in {"constructor", "prototype", "hitRule", "overlapFraction"}
                or not isinstance(v, (str, bool, int, float))
                or isinstance(v, float)
                and not math.isfinite(v)
                or isinstance(v, str)
                and len(v) > 256
                for k, v in extra.items()
            ):
                raise ValueError("invalid extension parameter")
        else:
            StandardParameters.model_validate(self.params)
        if (self.hitRule == "OVERLAP") != (self.overlapFraction is not None):
            raise ValueError("overlapFraction does not match hitRule")
        return self


class TaskSettings(BaseModel):
    model_config = ConfigDict(strict=True)

    schemaVersion: Literal["2.1", "2.2"]
    sourceOrigin: Literal["PLATFORM", "LOCAL_RTSP", "LOCAL_FILE"] | None = None
    runMode: Literal["PRODUCTION", "SHADOW"]
    assignmentId: str
    taskId: str
    taskVersion: int
    assignmentEpoch: int
    desiredState: Literal["RUNNING"]
    camera: dict[str, object] | None = None
    localSource: dict[str, object] | None = None

    inferenceResolution: InferenceResolution | None
    scenarios: list[ScenarioSettings] = Field(min_length=1, max_length=32)

    @model_validator(mode="after")
    def validate_origin_blocks(self) -> "TaskSettings":
        if self.schemaVersion == "2.2":
            if (
                self.sourceOrigin != "PLATFORM"
                or not isinstance(self.camera, dict)
                or self.localSource is not None
            ):
                raise ValueError("TaskSpec 2.2 platform assignment requires sourceOrigin=PLATFORM")
        return self
