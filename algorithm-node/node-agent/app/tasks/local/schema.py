"""Pydantic v2 validation and normalization schemas for local task configs."""

from __future__ import annotations

import math
import re
from typing import Any, Literal

from pydantic import BaseModel, ConfigDict, Field, ValidationError, field_validator, model_validator

from app.core.enums import ErrorCode
from app.core.errors import NodeApiError
from app.tasks.local.windows import ScheduleModel, check_float, check_int

_SCENARIO_RE = re.compile(r"^[a-z][a-z0-9_]{0,63}$")
_MODEL_RE = re.compile(r"^[a-zA-Z0-9_.-]{1,64}$")
_EXTRA_KEY_RE = re.compile(r"^[a-z][a-zA-Z0-9_]{0,63}$")
_RESERVED_EXTRA_KEYS = frozenset(
    {
        "constructor",
        "prototype",
        "hitRule",
        "overlapFraction",
        "confidence",
        "holdSeconds",
        "cooldownSeconds",
    }
)
_HIT_RULES = frozenset({"CENTER", "BOTTOM_CENTER", "OVERLAP"})
_REGION_MODES = frozenset({"INHERIT", "FULL", "CUSTOM"})
_REGION_TYPES = frozenset({"INCLUDE", "EXCLUDE"})
_RUN_MODES = frozenset({"PRODUCTION", "SHADOW"})
_PREVIEW_MODES = frozenset({"OFF", "ON_DEMAND", "ALWAYS"})


class SpecValidationError(NodeApiError, ValueError):
    """Dual ValueError + NodeApiError for local task spec validation."""

    def __init__(self, message: str) -> None:
        super().__init__(ErrorCode.INVALID_LOCAL_TASK, message, status=400)


class SamplingModel(BaseModel):
    model_config = ConfigDict(extra="ignore")

    mode: Literal["FPS", "EVERY_N_SECONDS"] = "FPS"
    value: float = 1.0

    @model_validator(mode="before")
    @classmethod
    def _validate_raw(cls, raw: Any) -> dict[str, Any]:
        if not isinstance(raw, dict):
            raise ValueError("采样配置格式无效")
        mode = str(raw.get("mode") or "FPS")
        if mode not in {"FPS", "EVERY_N_SECONDS"}:
            raise ValueError("采样模式仅支持 FPS 或 EVERY_N_SECONDS")
        val = raw.get("value")
        if not isinstance(val, (int, float)) or isinstance(val, bool) or val <= 0:
            raise ValueError("采样数值必须大于 0")
        if mode == "FPS" and val > 60:
            raise ValueError("每秒分析帧数不能超过 60")
        if mode == "EVERY_N_SECONDS" and val > 3600:
            raise ValueError("采样间隔不能超过 3600 秒")
        return {"mode": mode, "value": float(val)}


class PointModel(BaseModel):
    model_config = ConfigDict(extra="ignore")

    x: float
    y: float

    @model_validator(mode="before")
    @classmethod
    def _validate_point(cls, raw: Any) -> dict[str, float]:
        if not isinstance(raw, dict):
            raise ValueError("区域顶点格式无效")
        x, y = raw.get("x"), raw.get("y")
        if (
            not isinstance(x, (int, float))
            or not isinstance(y, (int, float))
            or isinstance(x, bool)
            or isinstance(y, bool)
            or not (0.0 <= float(x) <= 1.0)
            or not (0.0 <= float(y) <= 1.0)
        ):
            raise ValueError("区域顶点坐标必须归一化在 [0, 1] 区间")
        return {"x": round(float(x), 4), "y": round(float(y), 4)}


class RegionModel(BaseModel):
    model_config = ConfigDict(extra="ignore")

    type: Literal["INCLUDE", "EXCLUDE"] = "INCLUDE"
    points: list[PointModel]

    @model_validator(mode="before")
    @classmethod
    def _validate_region(cls, raw: Any) -> dict[str, Any]:
        if not isinstance(raw, dict):
            raise ValueError("区域配置项必须是对象")
        rtype = str(raw.get("type") or "INCLUDE")
        if rtype not in _REGION_TYPES:
            raise ValueError("区域类型仅支持 INCLUDE 或 EXCLUDE")
        pts = raw.get("points")
        if not isinstance(pts, list) or not (3 <= len(pts) <= 16):
            raise ValueError("每个多边形区域必须包含 3～16 个顶点")
        return {"type": rtype, "points": pts}


class EvidenceModel(BaseModel):
    model_config = ConfigDict(extra="ignore")

    saveRawImage: bool = False
    saveAnnotatedImage: bool = True
    preRecordSeconds: int = 0
    postRecordSeconds: int = 0

    @model_validator(mode="before")
    @classmethod
    def _validate_evidence(cls, raw: Any) -> dict[str, Any]:
        if not isinstance(raw, dict):
            raise ValueError("取证配置格式无效")
        return {
            "saveRawImage": bool(raw.get("saveRawImage", False)),
            "saveAnnotatedImage": bool(raw.get("saveAnnotatedImage", True)),
            "preRecordSeconds": check_int(
                raw.get("preRecordSeconds"), 0, 0, 300, "告警前录像秒数"
            ),
            "postRecordSeconds": check_int(
                raw.get("postRecordSeconds"), 0, 0, 300, "告警后录像秒数"
            ),
        }


class PreviewModel(BaseModel):
    model_config = ConfigDict(extra="ignore")

    rawEnabled: bool = False
    annotatedMode: Literal["OFF", "ON_DEMAND", "ALWAYS"] = "ON_DEMAND"
    width: int = 1280
    height: int = 720
    outputFps: float = 10.0


def _parse_preview(raw: Any, legacy_policy: Any = None) -> dict[str, Any]:
    default_mode = str(legacy_policy or "ON_DEMAND")
    if default_mode not in _PREVIEW_MODES:
        raise ValueError("预览策略仅支持 OFF / ON_DEMAND / ALWAYS")
    if raw is None:
        return PreviewModel(annotatedMode=default_mode).model_dump()  # type: ignore[arg-type]
    if not isinstance(raw, dict):
        raise ValueError("实时预览配置格式无效")
    mode = str(raw.get("annotatedMode") or default_mode)
    if mode not in _PREVIEW_MODES:
        raise ValueError("预览策略仅支持 OFF / ON_DEMAND / ALWAYS")
    return PreviewModel(
        rawEnabled=bool(raw.get("rawEnabled", False)),
        annotatedMode=mode,  # type: ignore[arg-type]
        width=check_int(raw.get("width"), 1280, 160, 7680, "预览画面宽度"),
        height=check_int(raw.get("height"), 720, 90, 4320, "预览画面高度"),
        outputFps=check_float(raw.get("outputFps"), 10.0, 0.5, 30.0, "预览帧率"),
    ).model_dump()


def _parse_regions(raw: Any) -> list[dict[str, Any]]:
    if raw is None:
        return []
    if not isinstance(raw, list) or len(raw) > 16:
        raise ValueError("检测区域数量最多 16 个")
    return [RegionModel.model_validate(item).model_dump() for item in raw]


def _parse_resolution(
    raw: Any,
    *,
    min_w: int = 160,
    min_h: int = 90,
    max_w: int = 7680,
    max_h: int = 4320,
    label: str = "分辨率",
) -> dict[str, int] | None:
    if raw is None:
        return None
    if not isinstance(raw, dict):
        raise ValueError(f"{label}格式无效")
    w, h = raw.get("width"), raw.get("height")
    if (
        not isinstance(w, int)
        or not isinstance(h, int)
        or isinstance(w, bool)
        or isinstance(h, bool)
        or not (min_w <= w <= max_w)
        or not (min_h <= h <= max_h)
    ):
        raise ValueError(f"{label}宽高需在 {min_w}～{max_w} / {min_h}～{max_h} 之间")
    return {"width": w, "height": h}


def _parse_extra_params(raw: Any) -> dict[str, int | float | bool | str]:
    if raw is None:
        return {}
    if not isinstance(raw, dict):
        raise ValueError("扩展参数格式无效")
    if len(raw) > 32:
        raise ValueError("单场景扩展参数最多 32 项")
    cleaned: dict[str, int | float | bool | str] = {}
    for key, val in raw.items():
        if (
            not isinstance(key, str)
            or not _EXTRA_KEY_RE.fullmatch(key)
            or key in _RESERVED_EXTRA_KEYS
        ):
            raise ValueError(f"扩展参数键名无效: {key}")
        if val is None:
            continue
        if isinstance(val, (bool, int)):
            cleaned[key] = val
        elif isinstance(val, float):
            if not math.isfinite(val):
                raise ValueError(f"扩展参数 {key} 必须为有限数字")
            cleaned[key] = val
        elif isinstance(val, str):
            if len(val) > 256:
                raise ValueError(f"扩展参数 {key} 文本长度不能超过 256")
            cleaned[key] = val
        else:
            raise ValueError(f"扩展参数 {key} 仅支持标量类型")
    return cleaned


class ScenarioBindingModel(BaseModel):
    model_config = ConfigDict(extra="ignore")

    taskScenarioId: str
    scenarioCode: str
    scenarioName: str
    modelCode: str | None = None
    confidence: float = 0.6
    holdSeconds: int = 2
    cooldownSeconds: int = 60
    hitRule: Literal["CENTER", "BOTTOM_CENTER", "OVERLAP"] = "BOTTOM_CENTER"
    overlapFraction: float | None = None
    sampling: SamplingModel | None = None
    trackFps: float = 1.0
    regionMode: Literal["INHERIT", "FULL", "CUSTOM"] = "INHERIT"
    regions: list[RegionModel] = Field(default_factory=list)
    evidence: EvidenceModel | None = None
    extraParams: dict[str, int | float | bool | str] = Field(default_factory=dict)

    @field_validator("scenarioCode", mode="before")
    @classmethod
    def _validate_code(cls, val: object) -> str:
        code = str(val or "").strip()
        if not _SCENARIO_RE.fullmatch(code):
            raise ValueError(f"场景编码格式无效: {code or '空'}")
        return code

    @field_validator("modelCode", mode="before")
    @classmethod
    def _validate_model_code(cls, val: object) -> str | None:
        if val is None or not str(val).strip():
            return None
        code = str(val).strip()
        if not _MODEL_RE.fullmatch(code):
            raise ValueError(f"模型编码格式无效: {code}")
        return code


def _assign_binding_ids(raw_scenarios: list[Any]) -> list[str]:
    used_ids: set[str] = set()
    explicit_ids: list[str | None] = []
    for item in raw_scenarios:
        if not isinstance(item, dict):
            raise ValueError("场景绑定配置格式无效")
        raw_bid = item.get("taskScenarioId")
        if raw_bid is not None and str(raw_bid).strip():
            bid = str(raw_bid).strip()
            if len(bid) > 64:
                raise ValueError(f"场景绑定编号长度不能超过 64: {bid}")
            if bid in used_ids:
                raise ValueError(f"检测场景绑定编号重复: {bid}，请修改后保存")
            used_ids.add(bid)
            explicit_ids.append(bid)
        else:
            explicit_ids.append(None)

    resolved: list[str] = []
    next_seq = 1
    for explicit_id in explicit_ids:
        if explicit_id is not None:
            resolved.append(explicit_id)
        else:
            while f"bind-{next_seq:02d}" in used_ids:
                next_seq += 1
            bid = f"bind-{next_seq:02d}"
            used_ids.add(bid)
            resolved.append(bid)
    return resolved


def validate_and_normalize_config(raw: Any) -> dict[str, Any]:
    """Validate raw local task JSON configuration and return normalized structure."""
    if not isinstance(raw, dict):
        raise SpecValidationError("任务配置必须是 JSON 对象")

    try:
        run_mode = str(raw.get("runMode") or "PRODUCTION")
        if run_mode not in _RUN_MODES:
            raise ValueError("运行模式仅支持 PRODUCTION 或 SHADOW")

        preview_cfg = _parse_preview(raw.get("preview"), raw.get("previewPolicy"))
        preview_policy = str(preview_cfg["annotatedMode"])

        raw_scenarios = raw.get("scenarios")
        if not isinstance(raw_scenarios, list) or not (1 <= len(raw_scenarios) <= 32):
            raise ValueError("请至少配置 1 个、最多 32 个分析场景")

        binding_ids = _assign_binding_ids(raw_scenarios)
        scenarios: list[dict[str, Any]] = []
        for item, binding_id in zip(raw_scenarios, binding_ids, strict=True):
            hit_rule = str(item.get("hitRule") or "BOTTOM_CENTER")
            if hit_rule not in _HIT_RULES:
                raise ValueError("命中规则仅支持 CENTER / BOTTOM_CENTER / OVERLAP")
            overlap = (
                check_float(item.get("overlapFraction"), 0.5, 0.0001, 1.0, "面积重合占比")
                if hit_rule == "OVERLAP"
                else None
            )
            region_mode = str(item.get("regionMode") or "INHERIT")
            if region_mode not in _REGION_MODES:
                raise ValueError("区域模式仅支持 INHERIT / FULL / CUSTOM")
            raw_sampling = item.get("sampling")
            binding_model = ScenarioBindingModel.model_validate(
                {
                    "taskScenarioId": binding_id,
                    "scenarioCode": item.get("scenarioCode"),
                    "scenarioName": str(
                        item.get("scenarioName") or item.get("scenarioCode") or ""
                    ).strip()[:64],
                    "modelCode": item.get("modelCode"),
                    "confidence": check_float(item.get("confidence"), 0.6, 0.05, 0.99, "置信度"),
                    "holdSeconds": check_int(item.get("holdSeconds"), 2, 0, 86400, "持续判定秒数"),
                    "cooldownSeconds": check_int(
                        item.get("cooldownSeconds"), 60, 0, 86400, "告警冷却秒数"
                    ),
                    "hitRule": hit_rule,
                    "overlapFraction": overlap,
                    "sampling": (
                        SamplingModel.model_validate(raw_sampling).model_dump()
                        if raw_sampling is not None
                        else None
                    ),
                    "trackFps": check_float(item.get("trackFps"), 1.0, 0.0, 120.0, "跟踪频率"),
                    "regionMode": region_mode,
                    "regions": (
                        _parse_regions(item.get("regions")) if region_mode == "CUSTOM" else []
                    ),
                    "evidence": (
                        EvidenceModel.model_validate(item.get("evidence")).model_dump()
                        if item.get("evidence") is not None
                        else None
                    ),
                    "extraParams": _parse_extra_params(item.get("extraParams")),
                }
            )
            scenarios.append(binding_model.model_dump())

        default_sampling_raw = raw.get("sampling")
        default_sampling = (
            SamplingModel.model_validate(default_sampling_raw).model_dump()
            if default_sampling_raw is not None
            else {"mode": "FPS", "value": 1.0}
        )
        default_ev_raw = raw.get("evidence")
        default_ev = (
            EvidenceModel.model_validate(default_ev_raw).model_dump()
            if default_ev_raw is not None
            else EvidenceModel().model_dump()
        )
        return {
            "runMode": run_mode,
            "loopPlayback": bool(raw.get("loopPlayback", False)),
            "previewPolicy": preview_policy,
            "preview": preview_cfg,
            "sampling": default_sampling,
            "schedule": ScheduleModel.model_validate(raw.get("schedule")).model_dump(),
            "inferenceResolution": _parse_resolution(
                raw.get("inferenceResolution"), label="推理分辨率"
            ),
            "referenceFrame": _parse_resolution(
                raw.get("referenceFrame"),
                min_w=1,
                min_h=1,
                max_w=32768,
                max_h=32768,
                label="参考帧尺寸",
            ),
            "sourceResolution": _parse_resolution(
                raw.get("sourceResolution"),
                min_w=1,
                min_h=1,
                max_w=32768,
                max_h=32768,
                label="原始视频尺寸",
            ),
            "defaultRegions": _parse_regions(raw.get("defaultRegions")),
            "evidence": default_ev,
            "scenarios": scenarios,
        }
    except ValidationError as exc:
        msg = "任务配置格式无效"
        errors = exc.errors()
        if errors:
            msg = str(errors[0].get("msg") or "").removeprefix("Value error, ").strip() or msg
        raise SpecValidationError(msg) from None
    except ValueError as exc:
        raise SpecValidationError(str(exc)) from None
