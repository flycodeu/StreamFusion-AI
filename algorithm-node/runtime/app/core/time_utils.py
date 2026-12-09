"""Shared UTC ISO formatting and observation window timestamp parsing."""

from __future__ import annotations

from collections.abc import Sequence
from datetime import UTC, datetime
from typing import Any


def utc_now_iso(dt: datetime | None = None) -> str:
    """Format an aware UTC timestamp in canonical Z-suffixed ISO-8601 form."""
    target = (
        dt.astimezone(UTC)
        if dt is not None and dt.tzinfo
        else (dt.replace(tzinfo=UTC) if dt is not None else datetime.now(UTC))
    )
    return target.isoformat().replace("+00:00", "Z")


def parse_iso_utc(raw: str) -> datetime | None:
    """Parse an ISO-8601 timestamp requiring timezone awareness; return UTC datetime."""
    if not isinstance(raw, str) or not raw.strip():
        return None
    try:
        parsed = datetime.fromisoformat(raw.strip().replace("Z", "+00:00"))
    except ValueError:
        return None
    if parsed.tzinfo is None:
        return None
    return parsed.astimezone(UTC)


def parse_window_pairs(raw_list: Sequence[Any]) -> list[tuple[datetime, datetime]]:
    """Parse raw {start, end} window dicts or models into aware UTC (start, end) tuples."""
    pairs: list[tuple[datetime, datetime]] = []
    for item in raw_list:
        if isinstance(item, dict):
            s_raw, e_raw = item.get("start"), item.get("end")
        else:
            s_raw = getattr(item, "start", None)
            e_raw = getattr(item, "end", None)
        if not isinstance(s_raw, str) or not isinstance(e_raw, str):
            continue
        start_dt = parse_iso_utc(s_raw)
        end_dt = parse_iso_utc(e_raw)
        if start_dt is not None and end_dt is not None:
            pairs.append((start_dt, end_dt))
    return pairs
