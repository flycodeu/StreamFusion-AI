"""Validate untrusted Runtime output before copying images or writing a durable report."""

import json

from app.event_records.handover_images import EventHandoverError


def validate_output(output: object) -> None:
    if (
        not isinstance(output, dict)
        or set(output) != {"schemaVersion", "data"}
        or type(output["schemaVersion"]) is not int
        or not 1 <= output["schemaVersion"] <= 65535
        or not isinstance(output["data"], dict)
        or not output["data"]
        or not _bounded(output["data"], 1)
    ):
        raise EventHandoverError("invalid structured output")
    try:
        encoded = json.dumps(output, ensure_ascii=False, separators=(",", ":"), allow_nan=False)
        size = len(encoded.encode("utf-8"))
    except (TypeError, ValueError) as exc:
        raise EventHandoverError("invalid structured output") from exc
    if size > 8192:
        raise EventHandoverError("structured output exceeds 8192 bytes")


def _bounded(value: object, depth: int) -> bool:
    if depth > 8:
        return False
    if isinstance(value, dict):
        return len(value) <= 64 and all(
            isinstance(k, str) and 1 <= len(k) <= 64 and _bounded(v, depth + 1)
            for k, v in value.items()
        )
    if isinstance(value, list):
        return len(value) <= 64 and all(_bounded(item, depth + 1) for item in value)
    return value is None or isinstance(value, (bool, int, float, str))
