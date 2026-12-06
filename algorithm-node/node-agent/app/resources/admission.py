import math
from typing import Any

from app.config.settings import Settings

MAX_INT32 = 2_147_483_647


def _opt_float(value: Any, *, lo: float, hi: float) -> float | None:
    if isinstance(value, bool) or not isinstance(value, (int, float)):
        return None
    v = float(value)
    if not math.isfinite(v) or v < lo or v > hi:
        return None
    return round(v, 1)


def _opt_int(value: Any, *, lo: int = 0, hi: int | None = MAX_INT32) -> int | None:
    if isinstance(value, bool) or not isinstance(value, (int, float)):
        return None
    f = float(value)
    if not math.isfinite(f):
        return None
    v = int(round(f))
    if v < lo or (hi is not None and v > hi):
        return None
    return v


def _vram_card_pairs(sample: dict[str, Any]) -> list[tuple[int, int]]:
    gpus = sample.get("gpus")
    if not isinstance(gpus, list):
        return []
    pairs: list[tuple[int, int]] = []
    for card in gpus:
        if not isinstance(card, dict):
            continue
        used = _opt_int(card.get("usedMiB"), lo=0)
        total = _opt_int(card.get("totalMiB"), lo=1)
        if used is not None and total is not None:
            pairs.append((used, total))
    return pairs


def max_single_gpu_free_vram_mib(sample: dict[str, Any]) -> int | None:
    pairs = _vram_card_pairs(sample)
    if pairs:
        return max(max(0, total - used) for used, total in pairs)
    gpu_raw = sample.get("gpuSummary")
    if not isinstance(gpu_raw, dict):
        return None
    used = _opt_int(gpu_raw.get("usedMiB"), lo=0)
    total = _opt_int(gpu_raw.get("totalMiB"), lo=1)
    if used is not None and total is not None:
        return max(0, total - used)
    return None


def extract_resources(sample: dict[str, Any]) -> dict[str, Any] | None:
    if not sample:
        return None
    gpu = sample.get("gpuSummary") if isinstance(sample.get("gpuSummary"), dict) else {}
    gpu_name_raw = gpu.get("primaryName") if isinstance(gpu, dict) else None
    gpu_name = str(gpu_name_raw)[:128] if isinstance(gpu_name_raw, str) and gpu_name_raw else None
    vram_used = _opt_int(gpu.get("usedMiB"), lo=0) if isinstance(gpu, dict) else None
    vram_total = _opt_int(gpu.get("totalMiB"), lo=0) if isinstance(gpu, dict) else None
    vram_pct = (
        _opt_float(gpu.get("vramPercent"), lo=0.0, hi=100.0) if isinstance(gpu, dict) else None
    )
    if vram_used is None or vram_total is None:
        pairs = _vram_card_pairs(sample)
        if pairs:
            vram_used = _opt_int(sum(u for u, _ in pairs), lo=0)
            vram_total = _opt_int(sum(t for _, t in pairs), lo=1)
            if vram_used is not None and vram_total is not None and vram_total > 0:
                vram_pct = _opt_float(100.0 * vram_used / vram_total, lo=0.0, hi=100.0)
    resources: dict[str, Any] = {
        "cpuPercent": _opt_float(sample.get("cpuPercent"), lo=0.0, hi=100.0),
        "cpuCores": _opt_int(sample.get("logical") or sample.get("physical"), lo=1, hi=4096),
        "memoryUsedMiB": _opt_int(sample.get("memoryUsedMiB"), lo=0),
        "memoryTotalMiB": _opt_int(sample.get("memoryTotalMiB"), lo=0),
        "memoryPercent": _opt_float(sample.get("memoryPercent"), lo=0.0, hi=100.0),
        "diskFreeMiB": _opt_int(sample.get("diskFreeMiB"), lo=0),
        "diskTotalMiB": _opt_int(sample.get("diskTotalMiB"), lo=0),
        "diskPercent": _opt_float(sample.get("diskPercent"), lo=0.0, hi=100.0),
        "gpuCount": _opt_int(gpu.get("count"), lo=0, hi=64) if isinstance(gpu, dict) else None,
        "gpuName": gpu_name,
        "gpuPercent": (
            _opt_float(gpu.get("gpuPercent"), lo=0.0, hi=100.0) if isinstance(gpu, dict) else None
        ),
        "vramUsedMiB": vram_used,
        "vramTotalMiB": vram_total,
        "vramPercent": vram_pct,
        "gpuTempC": (
            _opt_float(gpu.get("maxTempC"), lo=-50.0, hi=200.0) if isinstance(gpu, dict) else None
        ),
    }
    if all(v is None for v in resources.values()):
        return None
    return resources


def evaluate_admission_status(
    settings: Settings,
    *,
    runtime_online: bool,
    resources: dict[str, Any] | None,
    active_tasks: int,
    sample: dict[str, Any] | None = None,
    max_tasks: int | None = None,
) -> str:
    if not runtime_online:
        return "UNAVAILABLE"
    if max_tasks is not None and active_tasks >= max_tasks:
        return "SATURATED"
    if resources:
        mem_total = resources.get("memoryTotalMiB")
        mem_used = resources.get("memoryUsedMiB")
        if (
            settings.min_free_mem_mb > 0
            and isinstance(mem_total, int)
            and not isinstance(mem_total, bool)
            and isinstance(mem_used, int)
            and not isinstance(mem_used, bool)
            and max(0, mem_total - mem_used) < settings.min_free_mem_mb
        ):
            return "SATURATED"
        gpu_count = resources.get("gpuCount") or 0
        if settings.min_free_vram_mb > 0 and gpu_count > 0:
            best_free_vram = max_single_gpu_free_vram_mib(sample) if sample is not None else None
            if best_free_vram is None:
                vram_total = resources.get("vramTotalMiB")
                vram_used = resources.get("vramUsedMiB")
                if (
                    isinstance(vram_total, int)
                    and not isinstance(vram_total, bool)
                    and isinstance(vram_used, int)
                    and not isinstance(vram_used, bool)
                ):
                    best_free_vram = max(0, vram_total - vram_used)
            if best_free_vram is not None and best_free_vram < settings.min_free_vram_mb:
                return "SATURATED"
        cpu_pct = resources.get("cpuPercent")
        if (
            isinstance(cpu_pct, (int, float))
            and not isinstance(cpu_pct, bool)
            and cpu_pct >= settings.max_cpu_percent
        ):
            return "SATURATED"
        peaks = [
            float(val)
            for val in (
                resources.get("cpuPercent"),
                resources.get("memoryPercent"),
                resources.get("gpuPercent"),
                resources.get("vramPercent"),
            )
            if isinstance(val, (int, float)) and not isinstance(val, bool)
        ]
        if peaks and max(peaks) >= 80.0:
            return "DEGRADED"
    return "AVAILABLE"
