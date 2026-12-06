"""Runtime capability inventory endpoint."""

from __future__ import annotations

from fastapi import APIRouter, Request

from app.worker.supervisor import WorkerSupervisor

router = APIRouter()

DEFAULT_MODELS: list[dict[str, object]] = [
    {
        "code": "helmet_detector",
        "name": "安全帽检测",
        "scenarios": ["helmet_missing"],
    }
]

DEFAULT_SCENARIO_REVISIONS: dict[str, str] = {
    "helmet_missing": "standard-1",
}


@router.get("/capabilities")
async def capabilities(request: Request) -> dict[str, object]:
    supervisor: WorkerSupervisor = request.app.state.supervisor
    return {
        "mode": "worker",
        "models": DEFAULT_MODELS,
        "scenarioRevisions": DEFAULT_SCENARIO_REVISIONS,
        "runningTasks": supervisor.active_run_count(),
        "maxTasks": request.app.state.settings.max_workers,
        "availableSlots": supervisor.available_slots(),
    }
