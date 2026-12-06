"""Typed protocol models for local Agent <-> Runtime run supervision."""

from __future__ import annotations

import json
from datetime import datetime
from typing import Any, Literal
from uuid import UUID

from pydantic import AwareDatetime, BaseModel, ConfigDict, Field, SecretStr, field_validator

RunState = Literal[
    "PREPARING",
    "CONNECTING",
    "RUNNING",
    "DEGRADED",
    "RECONNECTING",
    "STOPPING",
    "STOPPED",
    "FAILED",
]

MAX_SPEC_JSON_BYTES = 256 * 1024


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


class StartRunRequest(BaseModel):
    model_config = ConfigDict(extra="forbid")

    runId: UUID
    agentInstanceId: str = Field(min_length=1, max_length=64)
    assignmentId: str = Field(pattern=r"^[1-9][0-9]{0,18}$")
    taskId: str = Field(pattern=r"^[1-9][0-9]{0,18}$")
    taskVersion: int = Field(gt=0)
    assignmentEpoch: int = Field(gt=0)
    sha256: str = Field(pattern=r"^[a-f0-9]{64}$")
    spec: dict[str, Any]
    streamUrl: SecretStr | None = None
    leaseExpiresAt: AwareDatetime | None = None
    windows: list[ObservationWindow] = Field(default_factory=list, max_length=128)

    @field_validator("streamUrl")
    @classmethod
    def bounded_stream_url(cls, value: SecretStr | None) -> SecretStr | None:
        if value is not None and len(value.get_secret_value()) > 2048:
            raise ValueError("streamUrl exceeds 2048 characters")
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
    lastResultAt: str | None = None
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
