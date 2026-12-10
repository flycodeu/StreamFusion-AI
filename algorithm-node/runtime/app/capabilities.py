"""Runtime capability inventory endpoint."""

from __future__ import annotations

import asyncio

from fastapi import APIRouter, Request

from app.model_loading.registry import ModelRegistry
from app.scenes.registry import supported_scenario_codes
from app.worker.supervisor import WorkerSupervisor

router = APIRouter()


def _inference_inventory(device_preference: str) -> dict[str, object]:
    """Report configured/effective inference execution provider without loading any model."""
    pref = device_preference if device_preference in {"auto", "cuda", "cpu"} else "auto"
    try:
        import onnxruntime as ort  # type: ignore[import-untyped]

        available = [str(p) for p in ort.get_available_providers()]
        ort_version = str(getattr(ort, "__version__", "") or "") or None
    except Exception:
        available = []
        ort_version = None

    cuda_available = "CUDAExecutionProvider" in available
    cpu_available = "CPUExecutionProvider" in available
    if pref == "cpu":
        active_provider = "CPUExecutionProvider" if cpu_available else "UNAVAILABLE"
        active_device = "cpu" if cpu_available else "unavailable"
    elif pref == "cuda":
        active_provider = "CUDAExecutionProvider" if cuda_available else "UNAVAILABLE"
        active_device = "cuda" if cuda_available else "unavailable"
    elif cuda_available:
        active_provider = "CUDAExecutionProvider"
        active_device = "cuda"
    elif cpu_available:
        active_provider = "CPUExecutionProvider"
        active_device = "cpu"
    else:
        active_provider = "UNAVAILABLE"
        active_device = "unknown"

    return {
        "configuredDevice": pref,
        "activeDevice": active_device,
        "activeProvider": active_provider,
        "cudaAvailable": cuda_available,
        "availableProviders": available,
        "onnxruntimeVersion": ort_version,
    }


@router.get("/capabilities")
async def capabilities(request: Request) -> dict[str, object]:
    supervisor: WorkerSupervisor = request.app.state.supervisor
    settings = request.app.state.settings
    installed = await asyncio.to_thread(ModelRegistry(settings.effective_models_dir()).scan)
    supported_scenes = supported_scenario_codes()

    by_code: dict[str, dict[str, object]] = {}
    revisions: dict[str, str] = {}
    for entry in installed:
        manifest = entry.manifest
        runnable_scenarios = [s for s in manifest.scenarios if s in supported_scenes]
        if not runnable_scenarios:
            continue
        existing = by_code.get(manifest.modelCode)
        labels = [manifest.labels[k] for k in sorted(manifest.labels)]
        if existing is None:
            by_code[manifest.modelCode] = {
                "code": manifest.modelCode,
                "name": manifest.name,
                "version": manifest.version,
                "sha256": entry.sha256,
                "labels": labels,
                "scenarios": list(runnable_scenarios),
            }
        else:
            merged = list(dict.fromkeys([*existing["scenarios"], *runnable_scenarios]))  # type: ignore[misc]
            existing["scenarios"] = merged
            if (manifest.version, entry.sha256) > (
                str(existing.get("version") or ""),
                str(existing.get("sha256") or ""),
            ):
                existing["version"] = manifest.version
                existing["sha256"] = entry.sha256
                existing["labels"] = labels
        for scene in runnable_scenarios:
            revisions.setdefault(scene, manifest.scenarioRevisions.get(scene, "standard-1"))

    models: list[dict[str, object]] = list(by_code.values())
    scenario_revisions = revisions
    inference = await asyncio.to_thread(_inference_inventory, settings.inference_device)

    return {
        "mode": "worker",
        "models": models,
        "scenarios": sorted(revisions),
        "scenarioRevisions": scenario_revisions,
        "runningTasks": supervisor.active_run_count(),
        "maxTasks": settings.max_workers,
        "availableSlots": supervisor.available_slots(),
        "inference": inference,
    }
