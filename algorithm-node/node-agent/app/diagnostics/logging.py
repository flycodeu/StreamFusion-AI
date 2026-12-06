"""Request correlation and bounded logs. Never log request bodies or raw URLs."""

import json
import logging
import re
import sys
import traceback
from contextvars import ContextVar
from datetime import datetime
from pathlib import Path
from typing import Any

from app.config.settings import DEFAULT_LOG_TIMEZONE
from app.diagnostics.archive import DatedLogHandler

trace_id: ContextVar[str] = ContextVar("trace_id", default="-")
TRACE_PATTERN = re.compile(r"^[a-f0-9]{32}$")
URL_CREDENTIALS = re.compile(r"(?i)([a-z][a-z0-9+.-]*://)[^/\s@]+@")
BEARER = re.compile(r"(?i)\bBearer\s+[^\s,;\"']+")
SECRETS = re.compile(
    r"""(?ix)(["']?(?:password|passwd|token|secret|api[_-]?key|access[_-]?key|
    access[_-]?token|authorization)["']?\s*[:=]\s*)"""
)


def redact(value: str) -> str:
    # Transport substitutions must not remove escapes inside a quoted secret value.
    value = _redact_secrets(value, quoted_only=True)
    value = URL_CREDENTIALS.sub(r"\1[REDACTED]@", value)
    value = BEARER.sub("Bearer [REDACTED]", value)
    return _redact_secrets(value, quoted_only=False)


def _redact_secrets(value: str, *, quoted_only: bool) -> str:
    safe: list[str] = []
    copied = 0
    while match := SECRETS.search(value, copied):
        start = match.end()
        safe.append(value[copied:start])
        if quoted_only and (start == len(value) or value[start] not in {'"', "'"}):
            copied = start
            continue
        safe.append("[REDACTED]")
        copied = _secret_end(value, start)
        if copied == len(value):
            break
    safe.append(value[copied:])
    return "".join(safe)


def _secret_end(value: str, start: int) -> int:
    """Quoted exception/JSON values may contain escaped quotes or end mid-value."""
    if start == len(value):
        return start
    quote = value[start]
    if quote in {'"', "'"}:
        index = start + 1
        while index < len(value):
            if value[index] == "\\":
                index += 2
            elif value[index] == quote:
                return index + 1
            else:
                index += 1
        return len(value)
    end = start
    while end < len(value) and not value[end].isspace() and value[end] not in ",;&}":
        end += 1
    return end


class TransportLogFilter(logging.Filter):
    def filter(self, record: logging.LogRecord) -> bool:
        # Transport debug/access logs contain raw URLs; use our route-only access log.
        return (
            not (
                record.name.split(".")[0] in {"httpx", "httpcore"}
                and record.levelno < logging.WARNING
            )
            and record.name != "uvicorn.access"
        )


class JsonFormatter(logging.Formatter):
    def __init__(self, service: str, log_timezone: str = DEFAULT_LOG_TIMEZONE) -> None:
        super().__init__()
        self.service = service
        self.timezone = datetime.strptime(log_timezone, "%z").tzinfo

    def format(self, record: logging.LogRecord) -> str:
        # Django request and CSRF messages interpolate the raw path, Host or Referer.
        request_log = record.name == "django.request" or record.name.startswith("django.security")
        if request_log:
            match = getattr(getattr(record, "request", None), "resolver_match", None)
            message = (
                f"{record.name} status={getattr(record, 'status_code', '-')} "
                f"route={getattr(match, 'route', '<unmatched>')}"
            )
        else:
            message = record.getMessage()
        payload: dict[str, Any] = {
            "timestamp": datetime.fromtimestamp(record.created, self.timezone).strftime(
                "%Y-%m-%d %H:%M:%S"
            ),
            "level": record.levelname,
            "service": self.service,
            "traceId": trace_id.get(),
            "message": redact(message)[:16384],
        }
        if (
            record.exc_info
            and not record.name.startswith("django.security")
            and (not request_log or record.levelno >= logging.ERROR)
        ):
            failure = traceback.TracebackException(*record.exc_info, lookup_lines=False)
            pending = [failure]
            while pending:
                current = pending.pop()
                # Source literals can escape credentials a second time. Keep locations, not source.
                current.stack = traceback.StackSummary.from_list(
                    [
                        traceback.FrameSummary(
                            frame.filename, frame.lineno, frame.name, lookup_line=False, line=""
                        )
                        for frame in current.stack
                    ]
                )
                if current.exc_type is not None and issubclass(current.exc_type, SyntaxError):
                    current.text = ""
                for nested in (current.__cause__, current.__context__):
                    if nested is not None:
                        pending.append(nested)
                if current.exceptions:
                    pending.extend(current.exceptions)
            payload["exception"] = redact("".join(failure.format()))[:16384]
        return json.dumps(payload, ensure_ascii=False)


def configure_logging(
    service: str,
    work_dir: Path,
    level: str,
    max_bytes: int,
    backups: int,
    log_timezone: str = DEFAULT_LOG_TIMEZONE,
    retention_days: int = 7,
) -> tuple[list[logging.Handler], int]:
    log_dir = work_dir / "logs"
    log_dir.mkdir(parents=True, exist_ok=True)
    console = logging.StreamHandler(sys.stderr)
    file_handler = DatedLogHandler(
        log_dir, service, max_bytes, backups, retention_days, log_timezone
    )
    root = logging.getLogger()
    previous = (list(root.handlers), root.level)
    formatter = JsonFormatter(service, log_timezone)
    for handler in (console, file_handler):
        handler.setFormatter(formatter)
        handler.addFilter(TransportLogFilter())
    root.handlers = [console, file_handler]
    root.setLevel(level)
    return previous


def restore_logging(previous: tuple[list[logging.Handler], int]) -> None:
    root = logging.getLogger()
    for handler in root.handlers:
        handler.close()
    root.handlers, level = previous
    root.setLevel(level)
