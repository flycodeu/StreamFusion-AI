"""Validated process settings. Loading does not create directories or contact services."""

import ipaddress
import os
import re
from pathlib import Path
from typing import Literal, Self
from urllib.parse import urlsplit

from pydantic import Field, SecretStr, field_validator, model_validator
from pydantic_settings import BaseSettings, SettingsConfigDict

PROJECT_DIR = Path(__file__).resolve().parents[1]


class Settings(BaseSettings):
    model_config = SettingsConfigDict(
        env_prefix="SF_AGENT_",
        env_file=PROJECT_DIR / ".env.local",
        env_file_encoding="utf-8",
        hide_input_in_errors=True,
        extra="forbid",
    )

    host: str = "127.0.0.1"
    port: int = Field(default=8100, ge=1, le=65535)
    work_dir: Path = PROJECT_DIR / ".run"
    http_keepalive_seconds: int = Field(default=5, ge=1, le=120)
    shutdown_grace_seconds: int = Field(default=15, ge=1, le=120)
    log_level: Literal["DEBUG", "INFO", "WARNING", "ERROR"] = "INFO"
    log_max_bytes: int = Field(default=10 * 1024 * 1024, ge=1024, le=100 * 1024 * 1024)
    log_backups: int = Field(default=5, ge=1, le=10)
    docs_enabled: bool = True

    platform_url: str = ""
    platform_token: SecretStr | None = None
    node_id: str = ""
    node_name: str = Field(default="", max_length=96)
    scenarios: dict[str, Literal["standard-1", "standard-2", "none-1"]] = Field(
        default_factory=dict, max_length=256
    )

    @model_validator(mode="after")
    def validate_node(self) -> Self:
        if not (self.platform_url or self.node_id or self.platform_token or self.scenarios):
            return self
        url = urlsplit(self.platform_url)
        if (
            url.scheme != "https"
            or not url.hostname
            or url.username is not None
            or url.password is not None
            or url.query
            or url.fragment
        ):
            raise ValueError("platform_url must be an HTTPS base URL")
        if not re.fullmatch(r"[A-Za-z0-9][A-Za-z0-9._-]{0,63}", self.node_id):
            raise ValueError("invalid node_id")
        if self.platform_token is None or not re.fullmatch(
            r"[!-~]{32,256}", self.platform_token.get_secret_value()
        ):
            raise ValueError("invalid platform_token")
        if any(not re.fullmatch(r"[a-z][a-z0-9_]{0,63}", key) for key in self.scenarios):
            raise ValueError("invalid scenario code")
        return self

    @field_validator("host")
    @classmethod
    def valid_host(cls, value: str) -> str:
        if value == "localhost":
            return value
        ipaddress.ip_address(value)
        return value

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
