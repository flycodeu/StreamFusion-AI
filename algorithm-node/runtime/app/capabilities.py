"""Runtime capability inventory endpoint."""

from __future__ import annotations

import asyncio

from fastapi import APIRouter, Request

from app.evidence.clip import encoder_available
from app.model_loading.registry import ModelRegistry
from app.scenes.registry import requires_subject_tracking, supported_scenario_codes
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

    summary = request.headers.get("X-Runtime-Summary") == "1"
    by_code: dict[str, dict[str, object]] = {}
    scenes_by_model: dict[str, set[str]] = {}
    revisions: dict[str, str] = {}
    # Registry order makes the first runnable version the default for each model code.
    for entry in installed:
        manifest = entry.manifest
        scenes = supported_scenes.intersection(manifest.scenarios)
        if not scenes:
            continue
        code = manifest.modelCode
        scenes_by_model.setdefault(code, set()).update(scenes)
        if code not in by_code:
            by_code[code] = {"code": code, "name": manifest.name}
            if not summary:
                by_code[code].update(
                    version=manifest.version,
                    sha256=entry.sha256,
                    labels=[manifest.labels[k] for k in sorted(manifest.labels)],
                )
        for scene in sorted(scenes):
            # Advertise a stronger revision only if it also handles the default one.
            if entry.supports(scene, revisions.get(scene)):
                revisions[scene] = entry.revision(scene)

    for code, model in by_code.items():
        model["scenarios"] = sorted(scenes_by_model[code])
    response: dict[str, object] = {
        "mode": "worker",
        "models": [by_code[code] for code in sorted(by_code)],
        "scenarioRevisions": revisions,
        "scenarioTracking": {code: requires_subject_tracking(code) for code in revisions},
        "alarmVideo": encoder_available(),
        "runningTasks": supervisor.active_run_count(),
        "maxTasks": settings.max_workers,
        "availableSlots": supervisor.available_slots(),
    }
    if not summary:
        response["scenarios"] = sorted(revisions)
        response["inference"] = await asyncio.to_thread(
            _inference_inventory, settings.inference_device
        )
    return response
