"""Validated process settings. Loading does not create directories or contact services."""

import ipaddress
import os
import re
from pathlib import Path
from typing import Literal, Self

from pydantic import Field, SecretStr, field_validator, model_validator
from pydantic_settings import SettingsConfigDict

from app.config.profile import PROJECT_DIR as PROJECT_DIR
from app.config.profile import ProfileSettings

DEFAULT_LOG_TIMEZONE = "+08:00"


def _is_loopback_host(host: str) -> bool:
    if host == "localhost":
        return True
    try:
        return ipaddress.ip_address(host).is_loopback
    except ValueError:
        return False


class Settings(ProfileSettings):
    model_config = SettingsConfigDict(
        env_prefix="SF_RUNTIME_",
        env_file=(PROJECT_DIR / ".env", PROJECT_DIR / ".env.local"),
        env_file_encoding="utf-8-sig",
        hide_input_in_errors=True,
        extra="forbid",
    )

    host: str = "127.0.0.1"
    port: int = Field(default=8101, ge=1, le=65535)
    work_dir: Path = PROJECT_DIR / ".run"
    http_keepalive_seconds: int = Field(default=5, ge=1, le=120)
    shutdown_grace_seconds: int = Field(default=15, ge=1, le=120)
    log_level: Literal["DEBUG", "INFO", "WARNING", "ERROR"] = "INFO"
    log_timezone: str = Field(
        default=DEFAULT_LOG_TIMEZONE, pattern=r"^[+-](?:[01][0-9]|2[0-3]):[0-5][0-9]$"
    )
    log_max_bytes: int = Field(default=10 * 1024 * 1024, ge=1024, le=100 * 1024 * 1024)
    log_backups: int = Field(default=5, ge=1, le=10)
    log_retention_days: int = Field(default=7, ge=1, le=365)
    docs_enabled: bool = True

    control_token: SecretStr | None = None
    max_workers: int = Field(default=64, ge=1, le=256)
    max_restarts: int = Field(default=3, ge=0, le=10)
    restart_window_seconds: int = Field(default=120, ge=10, le=3600)
    stall_timeout_seconds: float = Field(default=30.0, ge=0.5, le=300.0)
    stop_grace_seconds: float = Field(default=5.0, ge=0.5, le=60.0)
    worker_heartbeat_seconds: float = Field(default=2.0, ge=0.1, le=30.0)
    models_dir: Path | None = None
    evidence_staging_dir: Path | None = None
    evidence_max_bytes: int = Field(
        default=512 * 1024 * 1024, ge=1024 * 1024, le=100 * 1024 * 1024 * 1024
    )
    inference_device: Literal["auto", "cuda", "cpu"] = "auto"
    onnx_intra_threads: int = Field(default=0, ge=0, le=64)
    onnx_inter_threads: int = Field(default=1, ge=1, le=16)
    helmet_infer_missing_from_person: bool = True
    helmet_min_person_height_px: int = Field(default=60, ge=16, le=2000)

    def effective_models_dir(self) -> Path:
        if self.models_dir is None:
            return self.work_dir / "models"
        path = self.models_dir.expanduser()
        return (PROJECT_DIR / path if not path.is_absolute() else path).resolve()

    def effective_staging_dir(self) -> Path:
        if self.evidence_staging_dir is None:
            return self.work_dir / "evidence-staging"
        path = self.evidence_staging_dir.expanduser()
        return (PROJECT_DIR / path if not path.is_absolute() else path).resolve()

    @field_validator("control_token", mode="before")
    @classmethod
    def optional_control_token(cls, value: object) -> object:
        if isinstance(value, str) and value.strip() == "":
            return None
        return value

    @field_validator("control_token")
    @classmethod
    def valid_control_token(cls, value: SecretStr | None) -> SecretStr | None:
        if value is None:
            return None
        raw = value.get_secret_value()
        if not re.fullmatch(r"[!-~]{16,256}", raw):
            raise ValueError("control_token must be 16-256 printable ASCII characters")
        return value

    @field_validator("host")
    @classmethod
    def valid_host(cls, value: str) -> str:
        if value == "localhost":
            return value
        ipaddress.ip_address(value)
        return value

    @model_validator(mode="after")
    def validate_runtime_security_and_timeouts(self) -> Self:
        if not _is_loopback_host(self.host) and self.control_token is None:
            raise ValueError(
                "control_token is required when binding runtime to a non-loopback host"
            )
        if self.stall_timeout_seconds <= self.worker_heartbeat_seconds:
            raise ValueError("stall_timeout_seconds must exceed worker_heartbeat_seconds")
        if self.stop_grace_seconds >= self.shutdown_grace_seconds:
            raise ValueError("stop_grace_seconds must be smaller than shutdown_grace_seconds")
        return self

    @field_validator("work_dir")
    @classmethod
    def valid_work_dir(cls, value: Path) -> Path:
        path = value.expanduser()
        if not path.is_absolute():
            path = PROJECT_DIR / path
        path = path.resolve()
        ancestor = path
        while not ancestor.exists():
            ancestor = ancestor.parent
        if not ancestor.is_dir() or not os.access(ancestor, os.W_OK):
            raise ValueError("work_dir must be a directory with a writable existing ancestor")
        return path
