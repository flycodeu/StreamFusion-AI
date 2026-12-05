import json
import os
import tempfile
from collections.abc import Callable
from concurrent.futures import ThreadPoolExecutor
from pathlib import Path
from threading import Lock
from time import perf_counter
from typing import Any

from app.config.settings import Settings
from app.environment.discovery import media_tools, mysql, redis, runtime_env, seaweedfs, zlm
from app.environment.discovery.records import Observation
from app.resources.metrics import now


def _probe_specs(config: Settings) -> list[tuple[str, Callable[[], Observation]]]:
    return [
        ("node", lambda: runtime_env.probe_node_runtime(config)),
        ("runtime", lambda: runtime_env.probe_runtime(config)),
        ("zlm", lambda: zlm.probe(config)),
        (
            "gstreamer",
            lambda: media_tools.probe(
                "GStreamer", "gst-launch-1.0", config.gstreamer_bin, "--version"
            ),
        ),
        (
            "ffmpeg",
            lambda: media_tools.probe("FFmpeg", "ffmpeg", config.ffmpeg_bin, "-version"),
        ),
        ("mysql", lambda: mysql.probe(config)),
        ("redis", lambda: redis.probe(config)),
        ("seaweedfs", lambda: seaweedfs.probe(config)),
    ]


def _effective_config(config: Settings) -> list[dict[str, str]]:
    """Return allowlisted SF_AGENT_* values with secrets strictly redacted."""

    def secret_flag(val: object) -> str:
        return "已配置 (已脱敏)" if val is not None else "未设置"

    def opt(val: object) -> str:
        if val is None or val == "":
            return "未设置"
        return str(val)

    return [
        {"key": "SF_NODE_ENV", "value": config.environment, "group": "基础服务"},
        {"key": "SF_AGENT_HOST", "value": config.host, "group": "基础服务"},
        {"key": "SF_AGENT_PORT", "value": str(config.port), "group": "基础服务"},
        {"key": "SF_AGENT_RUNTIME_PORT", "value": str(config.runtime_port), "group": "基础服务"},
        {"key": "SF_AGENT_WORK_DIR", "value": str(config.work_dir), "group": "基础服务"},
        {"key": "SF_AGENT_LOG_LEVEL", "value": config.log_level, "group": "基础服务"},
        {"key": "SF_AGENT_LOG_TIMEZONE", "value": config.log_timezone, "group": "基础服务"},
        {
            "key": "SF_AGENT_ALLOWED_HOSTS",
            "value": opt(config.allowed_hosts),
            "group": "安全与传输",
        },
        {"key": "SF_AGENT_TLS_CERT", "value": opt(config.tls_cert), "group": "安全与传输"},
        {"key": "SF_AGENT_TLS_KEY", "value": secret_flag(config.tls_key), "group": "安全与传输"},
        {"key": "SF_AGENT_PLATFORM_URL", "value": opt(config.platform_url), "group": "平台同步"},
        {"key": "SF_AGENT_NODE_ID", "value": opt(config.node_id), "group": "平台同步"},
        {"key": "SF_AGENT_NODE_NAME", "value": opt(config.node_name), "group": "平台同步"},
        {
            "key": "SF_AGENT_PLATFORM_TOKEN",
            "value": secret_flag(config.platform_token),
            "group": "平台同步",
        },
        {"key": "SF_AGENT_MYSQL_HOST", "value": config.mysql_host, "group": "存储与缓存"},
        {"key": "SF_AGENT_MYSQL_PORT", "value": str(config.mysql_port), "group": "存储与缓存"},
        {"key": "SF_AGENT_MYSQL_DATABASE", "value": config.mysql_database, "group": "存储与缓存"},
        {"key": "SF_AGENT_MYSQL_USER", "value": config.mysql_user, "group": "存储与缓存"},
        {
            "key": "SF_AGENT_MYSQL_PASSWORD",
            "value": secret_flag(config.mysql_password),
            "group": "存储与缓存",
        },
        {"key": "SF_AGENT_REDIS_HOST", "value": config.redis_host, "group": "存储与缓存"},
        {"key": "SF_AGENT_REDIS_PORT", "value": str(config.redis_port), "group": "存储与缓存"},
        {
            "key": "SF_AGENT_REDIS_PASSWORD",
            "value": secret_flag(config.redis_password),
            "group": "存储与缓存",
        },
        {"key": "SF_AGENT_S3_HOST", "value": opt(config.s3_host), "group": "存储与缓存"},
        {"key": "SF_AGENT_S3_PORT", "value": str(config.s3_port), "group": "存储与缓存"},
        {"key": "SF_AGENT_S3_BUCKET", "value": opt(config.s3_bucket), "group": "存储与缓存"},
        {"key": "SF_AGENT_ZLM_HOST", "value": config.zlm_host, "group": "流媒体与工具"},
        {
            "key": "SF_AGENT_ZLM_HTTP_PORT",
            "value": opt(config.zlm_http_port),
            "group": "流媒体与工具",
        },
        {"key": "SF_AGENT_ZLM_INI", "value": opt(config.zlm_ini), "group": "流媒体与工具"},
        {"key": "SF_AGENT_ZLM_ROOT", "value": opt(config.zlm_root), "group": "流媒体与工具"},
        {
            "key": "SF_AGENT_ZLM_SECRET",
            "value": secret_flag(config.zlm_secret),
            "group": "流媒体与工具",
        },
        {"key": "SF_AGENT_FFMPEG_BIN", "value": opt(config.ffmpeg_bin), "group": "流媒体与工具"},
        {
            "key": "SF_AGENT_GSTREAMER_BIN",
            "value": opt(config.gstreamer_bin),
            "group": "流媒体与工具",
        },
    ]


def _summarize(rows: list[dict[str, Any]]) -> dict[str, int]:
    counts = {"total": len(rows), "ok": 0, "warn": 0, "error": 0, "muted": 0}
    for row in rows:
        lvl = str(row.get("level") or "neutral")
        if lvl in counts:
            counts[lvl] += 1
    return counts


def _persist_snapshot(path: Path, report: dict[str, Any]) -> None:
    path.parent.mkdir(parents=True, exist_ok=True)
    temporary: Path | None = None
    try:
        with tempfile.NamedTemporaryFile(
            mode="w", dir=path.parent, delete=False, encoding="utf-8"
        ) as stream:
            temporary = Path(stream.name)
            json.dump(report, stream, ensure_ascii=False)
            stream.flush()
            os.fsync(stream.fileno())
        temporary.replace(path)
    finally:
        if temporary:
            temporary.unlink(missing_ok=True)


class UnknownService(ValueError):
    pass


class Environment:
    def __init__(self, config: Settings, *, persist: bool = True) -> None:
        self.config = config
        self.persist = persist
        self.lock = Lock()
        self._full_at = 0.0
        self._updated: dict[str, float] = {}
        self.result: dict[str, Any] = {}

    def sample(self, force: bool = False, only: str | None = None) -> dict[str, Any]:
        requested = perf_counter()
        with self.lock:
            specs = dict(_probe_specs(self.config))
            if only is not None and only not in specs:
                raise UnknownService(only)
            if self.result:
                if only:
                    if self._updated[only] >= requested:
                        return self.result
                elif self._full_at >= requested or (not force and requested - self._full_at < 60):
                    return self.result

            full = only is None or not self.result
            if only and not full:
                updated_row = {**specs[only]().data(), "sampledAt": now()}
                rows = [
                    updated_row if row["key"] == only else row for row in self.result["services"]
                ]
            else:
                with ThreadPoolExecutor(max_workers=len(specs)) as pool:
                    jobs = [pool.submit(probe) for probe in specs.values()]
                    rows = [{**job.result().data(), "sampledAt": now()} for job in jobs]

            report = {
                "environment": self.config.environment,
                "sampledAt": now(),
                "summary": _summarize(rows),
                "services": rows,
                "effectiveConfig": _effective_config(self.config),
            }
            if self.persist:
                _persist_snapshot(self.config.work_dir / "environment.json", report)
            self.result = report
            finished = perf_counter()
            if full:
                self._full_at = finished
                self._updated = dict.fromkeys(specs, finished)
            elif only:
                self._updated[only] = finished
            return report
