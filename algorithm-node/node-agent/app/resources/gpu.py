import csv
import math
import shutil
import subprocess
from typing import Any

from app.resources.metrics import Value, Values


def _number(raw: str) -> float | None:
    cleaned = raw.strip()
    if not cleaned or cleaned.upper() in {"[N/A]", "N/A", "[NOT SUPPORTED]", "NOT SUPPORTED"}:
        return None
    try:
        parsed = float(cleaned)
        return round(parsed, 1) if math.isfinite(parsed) else None
    except ValueError:
        return None


def nvidia() -> list[Values]:
    executable = shutil.which("nvidia-smi")
    if not executable:
        return []
    fields = (
        "uuid",
        "name",
        "driver_version",
        "memory.total",
        "memory.used",
        "utilization.gpu",
        "temperature.gpu",
    )
    try:
        output = subprocess.check_output(
            [executable, "--query-gpu=" + ",".join(fields), "--format=csv,noheader,nounits"],
            timeout=4,
            stderr=subprocess.DEVNULL,
            encoding="utf-8",
            errors="replace",
            creationflags=getattr(subprocess, "CREATE_NO_WINDOW", 0),
        )
    except (OSError, subprocess.SubprocessError):
        return []

    cards: list[Values] = []
    for row in csv.reader(output.splitlines(), skipinitialspace=True):
        if len(row) != len(fields):
            continue
        uuid, name, driver, total_raw, used_raw, util_raw, temp_raw = (cell.strip() for cell in row)
        total_mib = _number(total_raw)
        used_mib = _number(used_raw)
        gpu_pct = _number(util_raw)
        temp_c = _number(temp_raw)
        mem_pct: Value = (
            round(100.0 * used_mib / total_mib, 1)
            if total_mib is not None and total_mib > 0 and used_mib is not None
            else None
        )
        cards.append(
            {
                "uuid": uuid or None,
                "name": name or "NVIDIA GPU",
                "driver": driver or None,
                "totalMiB": total_mib,
                "usedMiB": used_mib,
                "memoryPercent": mem_pct,
                "gpuPercent": gpu_pct,
                "temperatureC": temp_c,
                "source": "nvidia-smi",
            }
        )
    return cards


def _to_float(value: Any) -> float | None:
    if value is None or value == "":
        return None
    try:
        parsed = float(value)
        return parsed if math.isfinite(parsed) else None
    except (TypeError, ValueError):
        return None


def summarize(cards: list[dict[str, Any]]) -> dict[str, Any]:
    if not cards:
        return {
            "count": 0,
            "primaryName": None,
            "gpuPercent": None,
            "usedMiB": None,
            "totalMiB": None,
            "vramPercent": None,
            "maxTempC": None,
        }
    utils = [val for c in cards if (val := _to_float(c.get("gpuPercent"))) is not None]
    temps = [val for c in cards if (val := _to_float(c.get("temperatureC"))) is not None]
    used_vals = [val for c in cards if (val := _to_float(c.get("usedMiB"))) is not None]
    total_vals = [val for c in cards if (val := _to_float(c.get("totalMiB"))) is not None]

    used_sum = round(sum(used_vals), 1) if len(used_vals) == len(cards) else None
    total_sum = round(sum(total_vals), 1) if len(total_vals) == len(cards) else None
    vram_pct = (
        round(100.0 * used_sum / total_sum, 1)
        if used_sum is not None and total_sum is not None and total_sum > 0
        else None
    )
    return {
        "count": len(cards),
        "primaryName": cards[0].get("name"),
        "gpuPercent": round(max(utils), 1) if utils else None,
        "usedMiB": used_sum,
        "totalMiB": total_sum,
        "vramPercent": vram_pct,
        "maxTempC": round(max(temps), 1) if temps else None,
    }
