"""Schedule validation model and UTC observation window expansion for local tasks."""

from __future__ import annotations

import math
import re
from datetime import UTC, datetime, timedelta
from typing import Any, Literal

from pydantic import BaseModel, ConfigDict, Field, model_validator

from app.core.time_utils import utc_now_iso

TIME_RE = re.compile(r"^([01]\d|2[0-3]):([0-5]\d)$")
SHUTDOWN_RE = re.compile(r"^\d{4}-\d{2}-\d{2}T\d{2}:\d{2}(?::\d{2})?$")
SCHEDULE_MODES = frozenset({"CONTINUOUS", "PATROL", "INTERVAL"})


def check_int(raw: Any, default: int, lo: int, hi: int, label: str) -> int:
    if raw is None:
        return default
    if not isinstance(raw, (int, float)) or isinstance(raw, bool):
        raise ValueError(f"{label}必须是整数")
    val = int(round(float(raw)))
    if not (lo <= val <= hi):
        raise ValueError(f"{label}必须在 {lo}～{hi} 之间")
    return val


def check_float(raw: Any, default: float, lo: float, hi: float, label: str) -> float:
    if raw is None:
        return default
    if not isinstance(raw, (int, float)) or isinstance(raw, bool):
        raise ValueError(f"{label}必须是数字")
    val = float(raw)
    if not math.isfinite(val) or not (lo <= val <= hi):
        raise ValueError(f"{label}必须在 {lo}～{hi} 之间")
    return val


def parse_shutdown_dt(raw: str) -> datetime:
    if not SHUTDOWN_RE.fullmatch(raw):
        raise ValueError("停工时段格式须为 YYYY-MM-DDTHH:MM")
    fmt = "%Y-%m-%dT%H:%M:%S" if len(raw) == 19 else "%Y-%m-%dT%H:%M"
    return datetime.strptime(raw, fmt)


class ScheduleModel(BaseModel):
    model_config = ConfigDict(extra="ignore")

    mode: Literal["CONTINUOUS", "PATROL", "INTERVAL"] = "CONTINUOUS"
    intervalSeconds: int | None = None
    observeSeconds: int | None = None
    observeFrames: int | None = None
    timeoutSeconds: int | None = None
    times: list[str] = Field(default_factory=list)
    shifts: list[dict[str, Any]] = Field(default_factory=list)
    shutdowns: list[dict[str, str]] = Field(default_factory=list)

    @model_validator(mode="before")
    @classmethod
    def _validate_schedule(cls, raw: Any) -> dict[str, Any]:
        if raw is None:
            return {}
        if not isinstance(raw, dict):
            raise ValueError("运行计划格式无效")

        mode = str(raw.get("mode") or "CONTINUOUS")
        if mode not in SCHEDULE_MODES:
            raise ValueError("运行计划仅支持 CONTINUOUS / PATROL / INTERVAL")

        raw_shifts = raw.get("shifts") or []
        if not isinstance(raw_shifts, list) or len(raw_shifts) > 32:
            raise ValueError("班次时段最多 32 条")
        shifts: list[dict[str, Any]] = []
        for sh in raw_shifts:
            if not isinstance(sh, dict):
                raise ValueError("班次格式无效")
            days = sh.get("days")
            if not isinstance(days, list) or not days:
                raise ValueError("班次至少选择一个星期")
            clean_days = sorted({int(d) for d in days if isinstance(d, int) and 1 <= d <= 7})
            if not clean_days:
                raise ValueError("班次星期范围必须为 1～7")
            start, end = str(sh.get("start") or "")[:5], str(sh.get("end") or "")[:5]
            if not TIME_RE.fullmatch(start) or not TIME_RE.fullmatch(end) or start == end:
                raise ValueError("班次起止时间须为 HH:MM 且不能相等")
            shifts.append({"days": clean_days, "start": start, "end": end})

        raw_shutdowns = raw.get("shutdowns") or []
        if not isinstance(raw_shutdowns, list) or len(raw_shutdowns) > 32:
            raise ValueError("停工排除时段最多 32 条")
        shutdowns: list[dict[str, str]] = []
        for sd in raw_shutdowns:
            if not isinstance(sd, dict):
                raise ValueError("停工时段格式无效")
            s_str = str(sd.get("start") or "").strip()[:19]
            e_str = str(sd.get("end") or "").strip()[:19]
            if parse_shutdown_dt(e_str) <= parse_shutdown_dt(s_str):
                raise ValueError("停工排除结束时间必须晚于开始时间")
            shutdowns.append({"start": s_str, "end": e_str})

        if mode == "CONTINUOUS":
            return {"mode": mode, "shifts": shifts, "shutdowns": shutdowns}

        if mode == "PATROL":
            iv = check_int(raw.get("intervalSeconds"), 300, 10, 604800, "轮巡周期")
            ob = check_int(raw.get("observeSeconds"), 30, 5, 86400, "单次观察时长")
            if ob >= iv:
                raise ValueError("轮巡模式下单次观察时长须小于轮巡周期")
            to_sec = check_int(raw.get("timeoutSeconds"), 15, 1, 86400, "首帧超时")
            return {
                "mode": mode,
                "intervalSeconds": iv,
                "observeSeconds": ob,
                "timeoutSeconds": to_sec,
                "shifts": shifts,
                "shutdowns": shutdowns,
            }

        raw_times = raw.get("times") or []
        if not isinstance(raw_times, list) or len(raw_times) > 48:
            raise ValueError("固定时刻数量最多 48 个")
        times = sorted({str(t).strip()[:5] for t in raw_times if str(t).strip()})
        for t in times:
            if not TIME_RE.fullmatch(t):
                raise ValueError(f"巡检时刻格式无效: {t}")

        iv_raw = raw.get("intervalSeconds")
        iv_val = (
            None
            if times
            else check_int(7200 if iv_raw is None else iv_raw, 7200, 1, 604800, "检查间隔")
        )
        of_raw, ob_raw = raw.get("observeFrames"), raw.get("observeSeconds")
        if of_raw is not None:
            observe_frames: int | None = check_int(of_raw, 3, 1, 10000, "单次帧数")
            observe_sec: int | None = None
        else:
            observe_frames = None
            observe_sec = check_int(30 if ob_raw is None else ob_raw, 30, 1, 86400, "单次时长")
        to_sec = check_int(raw.get("timeoutSeconds"), 15, 1, 86400, "超时时间")
        return {
            "mode": mode,
            "intervalSeconds": iv_val,
            "observeSeconds": observe_sec,
            "observeFrames": observe_frames,
            "timeoutSeconds": to_sec,
            "times": times,
            "shifts": shifts,
            "shutdowns": shutdowns,
        }


def _append_merged(
    output: list[tuple[datetime, datetime]],
    start: datetime,
    end: datetime,
) -> None:
    if start >= end:
        return
    if output and start <= output[-1][1]:
        output[-1] = (output[-1][0], max(output[-1][1], end))
    else:
        output.append((start, end))


def compute_windows(
    config: dict[str, Any],
    *,
    now_utc: datetime | None = None,
    anchor_utc: datetime | None = None,
    tz_offset: str = "+08:00",
    horizon_hours: int = 12,
) -> list[dict[str, str]]:
    """Expand local schedule, shifts, and shutdowns into bounded UTC observation windows."""
    now = now_utc.astimezone(UTC) if now_utc is not None else datetime.now(UTC)
    anchor = (
        anchor_utc.replace(tzinfo=UTC)
        if anchor_utc is not None and anchor_utc.tzinfo is None
        else (anchor_utc.astimezone(UTC) if anchor_utc is not None else now)
    )
    clip_start = now - timedelta(seconds=60)
    clip_end = now + timedelta(hours=horizon_hours)
    tz = datetime.strptime(tz_offset, "%z").tzinfo or UTC

    raw_schedule = config.get("schedule")
    schedule: dict[str, Any] = raw_schedule if isinstance(raw_schedule, dict) else {}
    shifts = schedule.get("shifts") or []
    shutdowns = schedule.get("shutdowns") or []

    base_intervals: list[tuple[datetime, datetime]] = []
    if not shifts:
        base_intervals.append((clip_start, clip_end))
    else:
        local_start_date = clip_start.astimezone(tz).date() - timedelta(days=1)
        local_end_date = clip_end.astimezone(tz).date()
        day = local_start_date
        while day <= local_end_date:
            weekday = day.isoweekday()
            for sh in shifts:
                if weekday not in sh["days"]:
                    continue
                sh_h, sh_m = (int(p) for p in sh["start"][:5].split(":"))
                en_h, en_m = (int(p) for p in sh["end"][:5].split(":"))
                start_local = datetime(day.year, day.month, day.day, sh_h, sh_m, tzinfo=tz)
                end_day = day if (en_h, en_m) > (sh_h, sh_m) else day + timedelta(days=1)
                end_local = datetime(
                    end_day.year, end_day.month, end_day.day, en_h, en_m, tzinfo=tz
                )
                s_utc = max(clip_start, start_local.astimezone(UTC))
                e_utc = min(clip_end, end_local.astimezone(UTC))
                if s_utc < e_utc:
                    base_intervals.append((s_utc, e_utc))
            day += timedelta(days=1)

    base_intervals.sort()
    allowed: list[tuple[datetime, datetime]] = []
    for s_dt, e_dt in base_intervals:
        _append_merged(allowed, s_dt, e_dt)

    if isinstance(shutdowns, list):
        for sd in shutdowns:
            if not isinstance(sd, dict):
                continue
            try:
                sd_s = (
                    parse_shutdown_dt(str(sd.get("start") or ""))
                    .replace(tzinfo=tz)
                    .astimezone(UTC)
                )
                sd_e = (
                    parse_shutdown_dt(str(sd.get("end") or ""))
                    .replace(tzinfo=tz)
                    .astimezone(UTC)
                )
            except ValueError:
                continue
            next_allowed: list[tuple[datetime, datetime]] = []
            for s_dt, e_dt in allowed:
                if sd_e <= s_dt or sd_s >= e_dt:
                    next_allowed.append((s_dt, e_dt))
                else:
                    if sd_s > s_dt:
                        next_allowed.append((s_dt, sd_s))
                    if sd_e < e_dt:
                        next_allowed.append((sd_e, e_dt))
            allowed = next_allowed

    mode = str(schedule.get("mode") or "CONTINUOUS") if isinstance(schedule, dict) else "CONTINUOUS"
    if mode not in {"PATROL", "INTERVAL"}:
        return [
            {"start": utc_now_iso(s_dt), "end": utc_now_iso(e_dt)} for s_dt, e_dt in allowed[:128]
        ]

    duration = int(schedule.get("observeSeconds") or schedule.get("timeoutSeconds") or 30)
    iv = int(schedule.get("intervalSeconds") or 0)
    raw_times = schedule.get("times") if isinstance(schedule.get("times"), list) else []
    observations: list[tuple[datetime, datetime]] = []

    if iv > 0:
        for w_start, w_end in allowed:
            elapsed = (w_start - anchor).total_seconds()
            cycle = max(0, math.floor(elapsed / iv))
            cursor = anchor + timedelta(seconds=cycle * iv)
            while cursor < w_end and len(observations) < 128:
                o_s = max(w_start, cursor)
                o_e = min(w_end, cursor + timedelta(seconds=duration))
                _append_merged(observations, o_s, o_e)
                cursor += timedelta(seconds=iv)
    elif raw_times:
        sorted_times = sorted({str(t)[:5] for t in raw_times if TIME_RE.fullmatch(str(t)[:5])})
        for w_start, w_end in allowed:
            day = w_start.astimezone(tz).date() - timedelta(days=1)
            last_day = w_end.astimezone(tz).date()
            while day <= last_day and len(observations) < 128:
                for t_str in sorted_times:
                    hh, mm = (int(p) for p in t_str.split(":"))
                    trig = datetime(day.year, day.month, day.day, hh, mm, tzinfo=tz).astimezone(UTC)
                    if trig < anchor:
                        continue
                    o_s = max(w_start, trig)
                    o_e = min(w_end, trig + timedelta(seconds=duration))
                    _append_merged(observations, o_s, o_e)
                    if len(observations) >= 128:
                        break
                day += timedelta(days=1)
    else:
        observations = allowed

    return [
        {"start": utc_now_iso(s_dt), "end": utc_now_iso(e_dt)}
        for s_dt, e_dt in observations[:128]
    ]
