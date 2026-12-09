"""Validated process settings. Loading does not create directories or contact services."""

import ipaddress
import os
import re
from pathlib import Path
from typing import Literal, Self
from urllib.parse import urlsplit

from pydantic import Field, SecretStr, field_validator, model_validator
from pydantic_settings import SettingsConfigDict

from app.config.profile import PROJECT_DIR as PROJECT_DIR
from app.config.profile import ProfileSettings

DEFAULT_LOG_TIMEZONE = "+08:00"


class Settings(ProfileSettings):
    model_config = SettingsConfigDict(
        env_prefix="SF_AGENT_",
        env_file=(PROJECT_DIR / ".env", PROJECT_DIR / ".env.local"),
        env_file_encoding="utf-8-sig",
        hide_input_in_errors=True,
        extra="forbid",
    )

    allowed_hosts: str = ""
    host: str = "127.0.0.1"
    port: int = Field(default=8100, ge=1, le=65535)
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

    tls_cert: Path | None = None
    tls_key: Path | None = None
    mysql_host: str = "127.0.0.1"
    mysql_port: int = Field(default=3306, ge=1, le=65535)
    mysql_database: str = Field(default="streamfusion_node", pattern=r"^[A-Za-z0-9_]{1,64}$")
    mysql_user: str = "streamfusion_node"
    mysql_password: SecretStr | None = None
    mysql_ca: Path | None = None
    redis_host: str = "127.0.0.1"
    redis_port: int = Field(default=6379, ge=1, le=65535)
    redis_user: str = ""
    redis_password: SecretStr | None = None
    redis_tls: bool = False
    zlm_ini: Path | None = None
    zlm_root: Path | None = None
    zlm_host: str = "127.0.0.1"
    zlm_https: bool = False
    zlm_secret: SecretStr | None = None
    zlm_http_port: int | None = Field(default=None, ge=1, le=65535)
    zlm_rtsp_port: int | None = Field(default=None, ge=1, le=65535)
    gstreamer_bin: Path | None = None
    ffmpeg_bin: Path | None = None
    s3_host: str = ""
    s3_port: int = Field(default=8333, ge=1, le=65535)
    s3_bucket: str = ""
    s3_access_key: SecretStr | None = None
    s3_secret_key: SecretStr | None = None
    runtime_port: int = Field(default=8101, ge=1, le=65535)
    runtime_token: SecretStr | None = None
    runtime_log_dir: Path | None = None
    runtime_staging_dir: Path | None = None
    evidence_staging_max_bytes: int = Field(
        default=2 * 1024 * 1024 * 1024,
        ge=1024 * 1024,
        le=1024 * 1024 * 1024 * 1024,
    )
    lease_renew_interval_seconds: int = Field(default=15, ge=5, le=25)
    max_tasks: int | None = Field(default=None, ge=1, le=10000)
    min_free_mem_mb: int = Field(default=256, ge=0, le=1048576)
    min_free_vram_mb: int = Field(default=0, ge=0, le=1048576)
    max_cpu_percent: float = Field(default=95.0, ge=10.0, le=100.0)

    @field_validator("s3_access_key", "s3_secret_key")
    @classmethod
    def nonblank_s3_key(cls, value: SecretStr | None) -> SecretStr | None:
        return value if value and value.get_secret_value().strip() else None

    @field_validator(
        "ffmpeg_bin",
        "gstreamer_bin",
        "zlm_ini",
        "zlm_root",
        "runtime_log_dir",
        "runtime_staging_dir",
    )
    @classmethod
    def node_software_path(cls, value: Path | None) -> Path | None:
        return (PROJECT_DIR.parent / value).resolve() if value else None

    @field_validator(
        "tls_cert",
        "tls_key",
        "max_tasks",
        "runtime_token",
        "zlm_http_port",
        "zlm_rtsp_port",
        mode="before",
    )
    @classmethod
    def optional_blank_none(cls, value: object) -> object:
        return None if isinstance(value, str) and value.strip() == "" else value

    @field_validator("runtime_token")
    @classmethod
    def valid_runtime_token(cls, value: SecretStr | None) -> SecretStr | None:
        if value is None:
            return None
        raw = value.get_secret_value()
        if not re.fullmatch(r"[!-~]{16,256}", raw):
            raise ValueError("runtime_token must be 16-256 printable ASCII characters")
        return value

    @model_validator(mode="after")
    def validate_management(self) -> Self:
        if bool(self.tls_cert) != bool(self.tls_key):
            raise ValueError("configure tls_cert and tls_key together")
        if bool(self.s3_access_key) != bool(self.s3_secret_key):
            raise ValueError(
                "SF_AGENT_S3_ACCESS_KEY 与 SF_AGENT_S3_SECRET_KEY 必须同时填写或同时留空"
            )
        return self

    @field_validator("mysql_host", "redis_host", "zlm_host", "s3_host")
    @classmethod
    def endpoint_host(cls, value: str) -> str:
        if value and not re.fullmatch(r"[A-Za-z0-9_.:%-]{1,253}", value):
            raise ValueError("expected a host name or IP address")
        return value

    platform_url: str = ""
    platform_ca: Path | None = None

    @field_validator("platform_ca")
    @classmethod
    def platform_ca_file(cls, value: Path | None) -> Path | None:
        if value is None:
            return None
        path = (PROJECT_DIR / value).resolve()
        if not path.is_file():
            raise ValueError("SF_AGENT_PLATFORM_CA 需要可读的 PEM 证书文件")
        return path

    platform_token: SecretStr | None = None
    platform_preview_token: SecretStr | None = None
    node_id: str = ""
    node_name: str = Field(default="", max_length=96)
    scenarios: dict[str, Literal["standard-1", "standard-2", "none-1"]] = Field(
        default_factory=dict, max_length=256
    )

    @model_validator(mode="after")
    def validate_node(self) -> Self:
        if not (self.platform_url or self.node_id or self.platform_token or self.scenarios):
            return self
        try:
            url = urlsplit(self.platform_url)
            port = url.port
        except ValueError:
            raise ValueError("platform_url contains an invalid host or port") from None
        if (
            url.scheme not in {"http", "https"}
            or not url.hostname
            or port == 0
            or url.username is not None
            or url.password is not None
            or url.query
            or url.fragment
        ):
            raise ValueError("platform_url must be an HTTP or HTTPS base URL")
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
