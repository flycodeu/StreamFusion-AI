"""Authenticated local Agent <-> Runtime control API (/internal/runtime/v1/*)."""

from __future__ import annotations

import hmac
from typing import Annotated
from uuid import UUID

from fastapi import APIRouter, Depends, Header, HTTPException, Request, Response, status

from app.config.settings import Settings
from app.worker.protocol import (
    FenceRequest,
    FenceResponse,
    RenewLeaseRequest,
    RunListResponse,
    RunStatus,
    StartRunRequest,
    UpdateWindowsRequest,
)
from app.worker.supervisor import (
    SupervisorCapacityError,
    SupervisorConflict,
    WorkerSupervisor,
)


def _get_settings(request: Request) -> Settings:
    settings: Settings = request.app.state.settings
    return settings


def _get_supervisor(request: Request) -> WorkerSupervisor:
    supervisor: WorkerSupervisor = request.app.state.supervisor
    return supervisor


def _require_control_token(
    request: Request,
    x_runtime_token: Annotated[str | None, Header(alias="X-Runtime-Token")] = None,
) -> None:
    settings = _get_settings(request)
    if settings.control_token is None:
        return
    expected = settings.control_token.get_secret_value()
    if not x_runtime_token or not hmac.compare_digest(x_runtime_token, expected):
        raise HTTPException(status_code=status.HTTP_401_UNAUTHORIZED, detail="Unauthorized")


router = APIRouter(
    prefix="/internal/runtime/v1",
    tags=["Runtime Control"],
    dependencies=[Depends(_require_control_token)],
)


@router.get("/runs", response_model=RunListResponse)
async def list_runs(
    supervisor: Annotated[WorkerSupervisor, Depends(_get_supervisor)],
) -> RunListResponse:
    return RunListResponse(items=supervisor.list_runs(), runningTasks=supervisor.active_run_count())


@router.post("/runs", response_model=RunStatus)
async def start_run(
    payload: StartRunRequest,
    response: Response,
    supervisor: Annotated[WorkerSupervisor, Depends(_get_supervisor)],
) -> RunStatus:
    try:
        run_status, created = await supervisor.start_run(payload)
    except SupervisorConflict as exc:
        raise HTTPException(status_code=status.HTTP_409_CONFLICT, detail=str(exc)) from None
    except SupervisorCapacityError as exc:
        raise HTTPException(
            status_code=status.HTTP_503_SERVICE_UNAVAILABLE, detail=str(exc)
        ) from None
    response.status_code = status.HTTP_201_CREATED if created else status.HTTP_200_OK
    return run_status


@router.get("/runs/{run_id}", response_model=RunStatus)
async def get_run(
    run_id: UUID,
    supervisor: Annotated[WorkerSupervisor, Depends(_get_supervisor)],
) -> RunStatus:
    run_status = supervisor.get_run(str(run_id))
    if run_status is None:
        raise HTTPException(status_code=status.HTTP_404_NOT_FOUND, detail="Run not found")
    return run_status


@router.post("/runs/{run_id}/windows", response_model=RunStatus)
async def update_run_windows(
    run_id: UUID,
    payload: UpdateWindowsRequest,
    supervisor: Annotated[WorkerSupervisor, Depends(_get_supervisor)],
) -> RunStatus:
    run_status = await supervisor.update_windows(str(run_id), payload.windows)
    if run_status is None:
        raise HTTPException(status_code=status.HTTP_404_NOT_FOUND, detail="Run not found")
    return run_status


@router.put("/runs/{run_id}/lease", response_model=RunStatus)
async def renew_run_lease(
    run_id: UUID,
    payload: RenewLeaseRequest,
    supervisor: Annotated[WorkerSupervisor, Depends(_get_supervisor)],
) -> RunStatus:
    try:
        result = supervisor.renew_lease(str(run_id), payload.leaseExpiresAt)
    except SupervisorConflict as exc:
        raise HTTPException(status_code=status.HTTP_409_CONFLICT, detail=str(exc)) from exc
    if result is None:
        raise HTTPException(status_code=status.HTTP_404_NOT_FOUND, detail="Run not found")
    return result


@router.delete("/runs/{run_id}", response_model=RunStatus)
async def stop_run(
    run_id: UUID,
    supervisor: Annotated[WorkerSupervisor, Depends(_get_supervisor)],
) -> RunStatus:
    run_status = await supervisor.stop_run(str(run_id))
    if run_status is None:
        raise HTTPException(status_code=status.HTTP_404_NOT_FOUND, detail="Run not found")
    return run_status


@router.post("/fence", response_model=FenceResponse)
async def fence_runs(
    payload: FenceRequest,
    supervisor: Annotated[WorkerSupervisor, Depends(_get_supervisor)],
) -> FenceResponse:
    fenced = await supervisor.fence(payload.agentInstanceId)
    return FenceResponse(fenced=fenced)
