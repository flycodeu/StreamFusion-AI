"""Local task specification compiler and facade (re-exporting schema and windows)."""

from __future__ import annotations

import hashlib
import json
import math
from datetime import UTC, datetime
from decimal import Decimal
from itertools import pairwise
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
    "validate_frame_sampling",
]


def _sampling_to_fps(sampling: dict[str, Any], *, frame_limited: bool) -> float:
    value = float(sampling["value"])
    fps = 1.0 / value if sampling["mode"] == "EVERY_N_SECONDS" else value
    if frame_limited:
        # Rounding a reciprocal shifts the last sample across a hold or window boundary.
        return min(60.0, fps)
    return max(1e-4, min(60.0, round(fps, 6)))


def validate_frame_sampling(config: dict[str, Any]) -> None:
    """Check normalized submissions only, so existing local tasks can still be loaded."""
    schedule = config["schedule"]
    frames = schedule["observeFrames"]
    if frames is None:
        return
    limit = schedule["timeoutSeconds"]
    if schedule["intervalSeconds"] is not None:
        limit = min(limit, schedule["intervalSeconds"])
    else:
        # ScheduleModel returns sorted, unique HH:mm times. Include the overnight gap.
        starts = [(int(t[:2]) * 60 + int(t[3:])) * 60 for t in schedule["times"]]
        starts.append(starts[0] + 86400)
        limit = min(limit, min(end - start for start, end in pairwise(starts)))

    for index, item in enumerate(config["scenarios"], 1):
        sampling = item["sampling"] or config["sampling"]
        value = sampling["value"]
        by_interval = sampling["mode"] == "EVERY_N_SECONDS"
        if not math.isfinite(value) or (by_interval and value < 1 / 60):
            raise SpecValidationError(f"第 {index} 个场景的采样率须大于 0 且不超过每秒 60 帧。")
        # Compare in seconds for intervals and sample steps for FPS, without division.
        configured = Decimal(str(value))
        span = (frames - 1) * configured if by_interval else frames - 1
        units_per_second = 1 if by_interval else configured
        if span >= limit * units_per_second:
            raise SpecValidationError(
                f"第 {index} 个场景无法在超时或下次触发前取够帧，请减少帧数或提高采样率。"
            )
        if item["holdSeconds"] * units_per_second > span:
            raise SpecValidationError(
                f"第 {index} 个场景的持续判定超过首末帧间隔，请缩短判定时间或增加帧数。"
            )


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
    frame_limited = cfg["schedule"]["observeFrames"] is not None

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
                "inferFps": _sampling_to_fps(sampling, frame_limited=frame_limited),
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
