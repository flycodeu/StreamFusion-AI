"""Local task specification compiler and facade (re-exporting schema and windows)."""

from __future__ import annotations

import hashlib
import json
from datetime import UTC, datetime
from typing import Any

from app.core.enums import DesiredState
from app.core.time_utils import utc_now_iso
from app.tasks.local.schema import (
    EvidenceModel,
    PointModel,
    PreviewModel,
    RegionModel,
    SamplingModel,
    ScenarioBindingModel,
    SpecValidationError,
    validate_and_normalize_config,
)
from app.tasks.local.windows import ScheduleModel, compute_windows

__all__ = [
    "EvidenceModel",
    "PointModel",
    "PreviewModel",
    "RegionModel",
    "SamplingModel",
    "ScenarioBindingModel",
    "ScheduleModel",
    "SpecValidationError",
    "build_runtime_spec",
    "compute_windows",
    "validate_and_normalize_config",
]


def _sampling_to_fps(sampling: dict[str, Any]) -> float:
    val = float(sampling["value"])
    if sampling["mode"] == "EVERY_N_SECONDS":
        return max(1e-4, min(60.0, round(1.0 / val, 6)))
    return max(1e-4, min(60.0, round(val, 6)))


def build_runtime_spec(
    task_id: int,
    name: str,
    version: int,
    source_display: str,
    config: dict[str, Any],
    *,
    source_type: str = "RTSP",
    schedule_anchor: datetime | None = None,
) -> tuple[dict[str, Any], str]:
    """Compile normalized local config into a unified TaskSpec 2.2 dict + sha256 digest."""
    del source_display  # Keep host filesystem paths and stream URLs out of TaskSpec 2.2.
    cfg = validate_and_normalize_config(config)
    default_sampling = cfg["sampling"]
    default_regions = cfg["defaultRegions"]
    default_ev = cfg["evidence"]

    compiled_scenarios: list[dict[str, Any]] = []
    for item in cfg["scenarios"]:
        sampling = item.get("sampling") or default_sampling
        ev = item.get("evidence") or default_ev
        mode = item.get("regionMode") or "INHERIT"
        regions = (
            []
            if mode == "FULL"
            else (item.get("regions") or [] if mode == "CUSTOM" else default_regions)
        )
        extras = dict(item.get("extraParams") or {})
        params: dict[str, Any] = {
            "confidence": float(item["confidence"]),
            "holdSeconds": int(item["holdSeconds"]),
            "cooldownSeconds": int(item["cooldownSeconds"]),
            **extras,
        }
        raw_track_fps = item.get("trackFps")
        track_fps_compiled = float(raw_track_fps) if raw_track_fps is not None else 1.0
        compiled_scenarios.append(
            {
                "taskScenarioId": item["taskScenarioId"],
                "scenarioCode": item["scenarioCode"],
                "scenarioName": item["scenarioName"],
                "modelCode": item.get("modelCode"),
                "parameterRevision": "standard-2" if extras else "standard-1",
                "inferFps": _sampling_to_fps(sampling),
                "trackFps": track_fps_compiled,
                "params": params,
                "hitRule": item["hitRule"],
                "overlapFraction": item["overlapFraction"],
                "regions": regions,
                "evidence": ev,
            }
        )

    is_file = str(source_type).upper() == "FILE"
    source_origin = "LOCAL_FILE" if is_file else "LOCAL_RTSP"
    anchor_dt = schedule_anchor or datetime(2026, 12, 1, 0, 0, tzinfo=UTC)

    spec: dict[str, Any] = {
        "schemaVersion": "2.2",
        "sourceOrigin": source_origin,
        "taskId": f"local-{task_id}",
        "taskVersion": int(version),
        "assignmentId": f"local-{task_id}",
        "assignmentEpoch": 1,
        "desiredState": DesiredState.RUNNING.value,
        "taskName": name,
        "runMode": cfg["runMode"],
        "timezone": "Asia/Shanghai",
        "camera": None,
        "localSource": {
            "sourceName": name[:128] or f"local-{task_id}",
            "streamRef": f"local-source-{task_id}",
            "loopPlayback": bool(cfg["loopPlayback"]) if is_file else False,
            "referenceFrame": cfg["referenceFrame"],
            "sourceResolution": cfg["sourceResolution"] or cfg["referenceFrame"],
        },
        "schedule": cfg["schedule"],
        "defaultRegions": default_regions,
        "inferenceResolution": cfg["inferenceResolution"],
        "runtime": {
            "preview": dict(cfg["preview"]),
            "evidence": default_ev,
        },
        "scenarios": compiled_scenarios,
        "scheduleAnchor": utc_now_iso(anchor_dt),
    }
    raw_bytes = json.dumps(spec, ensure_ascii=False, sort_keys=True).encode("utf-8")
    return spec, hashlib.sha256(raw_bytes).hexdigest()
