"""Shared UTC ISO formatting, timestamp parsing, and PID sanitization."""

from __future__ import annotations

from datetime import UTC, datetime


def utc_now_iso(dt: datetime | None = None) -> str:
    """Format an aware UTC timestamp in canonical Z-suffixed ISO-8601 form."""
    if dt is None:
        return datetime.now(UTC).isoformat().replace("+00:00", "Z")
    aware = dt.replace(tzinfo=UTC) if dt.tzinfo is None else dt.astimezone(UTC)
    return aware.isoformat().replace("+00:00", "Z")


def parse_iso_utc(raw: str | None) -> datetime | None:
    """Parse an ISO-8601 string requiring timezone awareness; return UTC datetime."""
    if not raw or not isinstance(raw, str):
        return None
    try:
        parsed = datetime.fromisoformat(raw.strip().replace("Z", "+00:00"))
    except ValueError:
        return None
    return parsed.astimezone(UTC) if parsed.tzinfo is not None else None


def safe_pid(value: object) -> int | None:
    """Validate and return a positive OS process ID, or None."""
    if isinstance(value, int) and not isinstance(value, bool) and value > 0:
        return value
    return None
