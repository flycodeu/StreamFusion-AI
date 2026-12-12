"""Typed protocol models for local Agent <-> Runtime run supervision."""

from __future__ import annotations

import json
from datetime import datetime
from typing import Any, Literal
from uuid import UUID

from pydantic import (
    AwareDatetime,
    BaseModel,
    ConfigDict,
    Field,
    SecretStr,
    field_validator,
    model_validator,
)

from app.core.enums import RunState

MAX_SPEC_JSON_BYTES = 256 * 1024
MAX_STREAM_URL_CHARS = 8192


class ObservationWindow(BaseModel):
    model_config = ConfigDict(extra="forbid")

    start: str = Field(min_length=1, max_length=64)
    end: str = Field(min_length=1, max_length=64)

    @field_validator("start", "end")
    @classmethod
    def timezone_aware_iso(cls, value: str) -> str:
        try:
            parsed = datetime.fromisoformat(value.replace("Z", "+00:00"))
        except ValueError as exc:
            raise ValueError("timestamp must be ISO-8601") from exc
        if parsed.tzinfo is None:
            raise ValueError("timestamp must include timezone offset or Z")
        return value

    @model_validator(mode="after")
    def window_order(self) -> ObservationWindow:
        if datetime.fromisoformat(self.end) <= datetime.fromisoformat(self.start):
            raise ValueError("observation window end must be after its start")
        return self


class PreviewTarget(BaseModel):
    model_config = ConfigDict(extra="forbid")

    pushBaseUrl: str = Field(min_length=1, max_length=512)
    ffmpegBin: str | None = Field(default=None, max_length=512)


class StartRunRequest(BaseModel):
    model_config = ConfigDict(extra="forbid")

    runId: UUID
    agentInstanceId: str = Field(min_length=1, max_length=64)
    assignmentId: str = Field(pattern=r"^(?:[1-9][0-9]{0,18}|local-[1-9][0-9]{0,18})$")
    taskId: str = Field(pattern=r"^(?:[1-9][0-9]{0,18}|local-[1-9][0-9]{0,18})$")
    taskVersion: int = Field(gt=0)
    assignmentEpoch: int = Field(gt=0)
    sha256: str = Field(pattern=r"^[a-f0-9]{64}$")
    spec: dict[str, Any]
    streamUrl: SecretStr | None = None
    leaseExpiresAt: AwareDatetime | None = None
    windows: list[ObservationWindow] = Field(default_factory=list, max_length=128)
    previewTarget: PreviewTarget | None = None

    @field_validator("streamUrl")
    @classmethod
    def bounded_stream_url(cls, value: SecretStr | None) -> SecretStr | None:
        if value is not None and len(value.get_secret_value()) > MAX_STREAM_URL_CHARS:
            raise ValueError(f"streamUrl exceeds {MAX_STREAM_URL_CHARS} characters")
        return value

    @field_validator("spec")
    @classmethod
    def bounded_spec(cls, value: dict[str, Any]) -> dict[str, Any]:
        encoded = json.dumps(value, ensure_ascii=False).encode("utf-8")
        if len(encoded) > MAX_SPEC_JSON_BYTES:
            raise ValueError("spec payload exceeds 256 KiB")
        return value


class UpdateWindowsRequest(BaseModel):
    model_config = ConfigDict(extra="forbid")

    windows: list[ObservationWindow] = Field(default_factory=list, max_length=128)


class RenewLeaseRequest(BaseModel):
    model_config = ConfigDict(extra="forbid")

    leaseExpiresAt: AwareDatetime


class FenceRequest(BaseModel):
    model_config = ConfigDict(extra="forbid")

    agentInstanceId: str = Field(min_length=1, max_length=64)
    scope: Literal["ALL", "PLATFORM", "LOCAL"] = "ALL"


class ProbeSourceRequest(BaseModel):
    model_config = ConfigDict(extra="forbid")

    sourceUrl: SecretStr
    timeoutSeconds: float = Field(default=5.0, ge=1.0, le=15.0)

    @field_validator("sourceUrl")
    @classmethod
    def bounded_source_url(cls, value: SecretStr) -> SecretStr:
        raw = value.get_secret_value().strip()
        if not raw:
            raise ValueError("sourceUrl must not be blank")
        if len(raw) > MAX_STREAM_URL_CHARS:
            raise ValueError(f"sourceUrl exceeds {MAX_STREAM_URL_CHARS} characters")
        return value


class ProbeSourceResponse(BaseModel):
    width: int
    height: int
    codec: str
    fps: float | None = None
    isFile: bool
    imageDataUrl: str


class SourceHealth(BaseModel):
    sourceState: Literal["CONNECTING", "HEALTHY", "RECONNECTING", "FAILED", "UNKNOWN"]
    reasonCode: str | None = Field(default=None, pattern=r"^SOURCE_[A-Z_]{1,48}$")
    changedAt: str
    lastFrameAt: str | None = None
    lastObservedAt: str | None = None
    interruptedAt: str | None = None
    recoveredAt: str | None = None


class RunStatus(BaseModel):
    runId: str
    agentInstanceId: str
    assignmentId: str
    taskId: str
    taskVersion: int
    assignmentEpoch: int
    sha256: str
    actualState: RunState
    phase: str
    pid: int | None = None
    startedAt: str
    updatedAt: str
    lastHealthyAt: str | None = None
    lastFrameAt: str | None = None
    lastInferenceAt: str | None = None
    firstObservedAt: str | None = None
    lastResultAt: str | None = None
    sourceHealth: SourceHealth | None = None
    restartCount: int = 0
    exitCode: int | None = None
    signal: str | None = None
    stderrTail: str = ""
    reasonCode: str | None = None
    message: str | None = None


class RunListResponse(BaseModel):
    items: list[RunStatus]
    runningTasks: int


class FenceResponse(BaseModel):
    fenced: int


class PreviewLeaseRequest(BaseModel):
    viewerId: str | None = Field(default=None, min_length=1, max_length=64)
    ttlSeconds: float = Field(default=30.0, ge=5.0, le=120.0)
    pushBaseUrl: str | None = Field(default=None, max_length=512)
    ffmpegBin: str | None = Field(default=None, max_length=512)


class PreviewLeaseResponse(BaseModel):
    runId: UUID
    viewerId: str
    mode: str
    rawEnabled: bool
    activeViewers: int
    expiresAt: str
    app: str
    streamId: str
    rawStreamId: str | None = None
    publishBaseUrl: str | None = None
