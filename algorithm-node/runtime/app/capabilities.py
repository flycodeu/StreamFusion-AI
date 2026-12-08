"""Runtime capability inventory endpoint."""

from __future__ import annotations

import asyncio

from fastapi import APIRouter, Request

from app.model_loading.registry import ModelRegistry
from app.scenes.registry import supported_scenario_codes
from app.worker.supervisor import WorkerSupervisor

router = APIRouter()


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

    return {
        "mode": "worker",
        "models": models,
        "scenarios": sorted(revisions),
        "scenarioRevisions": scenario_revisions,
        "runningTasks": supervisor.active_run_count(),
        "maxTasks": settings.max_workers,
        "availableSlots": supervisor.available_slots(),
    }
