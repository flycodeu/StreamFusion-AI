"""Authenticated local Agent <-> Runtime control API (/internal/runtime/v1/*)."""

from __future__ import annotations

import asyncio
import hmac
from typing import Annotated
from uuid import UUID

from fastapi import APIRouter, Depends, Header, Query, Request, Response, status

from app.config.settings import Settings
from app.core.enums import RuntimeErrorCode
from app.core.errors import (
    BadRequestError,
    NotFoundError,
    UnauthorizedError,
    UpstreamError,
)
from app.diagnostics.logging import redact
from app.sources.probe import probe_source
from app.worker.admission import InferencePolicy
from app.worker.protocol import (
    FenceRequest,
    FenceResponse,
    PreviewLeaseRequest,
    PreviewLeaseResponse,
    ProbeSourceRequest,
    ProbeSourceResponse,
    RenewLeaseRequest,
    RunListResponse,
    RunStatus,
    StartRunRequest,
    UpdateWindowsRequest,
)
from app.worker.supervisor import WorkerSupervisor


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
        raise UnauthorizedError("Unauthorized")


router = APIRouter(
    prefix="/internal/runtime/v1",
    tags=["Runtime Control"],
    dependencies=[Depends(_require_control_token)],
)


@router.get("/inference")
async def inference_snapshot(
    supervisor: Annotated[WorkerSupervisor, Depends(_get_supervisor)],
) -> dict[str, object]:
    installed = await supervisor.admission.installed()
    return supervisor.admission.snapshot(supervisor.list_runs(), installed)


@router.post("/inference/policy")
async def inference_policy(
    payload: InferencePolicy,
    supervisor: Annotated[WorkerSupervisor, Depends(_get_supervisor)],
) -> dict[str, object]:
    installed = await supervisor.admission.installed()
    supervisor.admission.apply(payload, installed)
    return supervisor.admission.snapshot(supervisor.list_runs(), installed)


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
    run_status, created = await supervisor.start_run(payload)
    response.status_code = status.HTTP_201_CREATED if created else status.HTTP_200_OK
    return run_status


@router.get("/runs/{run_id}", response_model=RunStatus)
async def get_run(
    run_id: UUID,
    supervisor: Annotated[WorkerSupervisor, Depends(_get_supervisor)],
) -> RunStatus:
    run_status = supervisor.get_run(str(run_id))
    if run_status is None:
        raise NotFoundError("Run not found", code=RuntimeErrorCode.RUN_NOT_FOUND)
    return run_status


@router.post("/runs/{run_id}/windows", response_model=RunStatus)
async def update_run_windows(
    run_id: UUID,
    payload: UpdateWindowsRequest,
    supervisor: Annotated[WorkerSupervisor, Depends(_get_supervisor)],
) -> RunStatus:
    run_status = await supervisor.update_windows(str(run_id), payload.windows)
    if run_status is None:
        raise NotFoundError("Run not found", code=RuntimeErrorCode.RUN_NOT_FOUND)
    return run_status


@router.put("/runs/{run_id}/lease", response_model=RunStatus)
async def renew_run_lease(
    run_id: UUID,
    payload: RenewLeaseRequest,
    supervisor: Annotated[WorkerSupervisor, Depends(_get_supervisor)],
) -> RunStatus:
    result = await supervisor.renew_lease(str(run_id), payload.leaseExpiresAt)
    if result is None:
        raise NotFoundError("Run not found", code=RuntimeErrorCode.RUN_NOT_FOUND)
    return result


@router.delete("/runs/{run_id}", response_model=RunStatus)
async def stop_run(
    run_id: UUID,
    supervisor: Annotated[WorkerSupervisor, Depends(_get_supervisor)],
    handover: bool = False,
) -> RunStatus:
    run_status = await supervisor.stop_run(str(run_id), handover=handover)
    if run_status is None:
        raise NotFoundError("Run not found", code=RuntimeErrorCode.RUN_NOT_FOUND)
    return run_status


@router.post("/fence", response_model=FenceResponse)
async def fence_runs(
    payload: FenceRequest,
    supervisor: Annotated[WorkerSupervisor, Depends(_get_supervisor)],
) -> FenceResponse:
    fenced = await supervisor.fence(payload.agentInstanceId, scope=payload.scope)
    return FenceResponse(fenced=fenced)


@router.post("/sources/probe", response_model=ProbeSourceResponse)
async def probe_media_source(payload: ProbeSourceRequest) -> ProbeSourceResponse:
    try:
        return await asyncio.to_thread(
            probe_source,
            payload.sourceUrl.get_secret_value(),
            payload.timeoutSeconds,
        )
    except ValueError as exc:
        raise BadRequestError(redact(str(exc))) from None
    except (RuntimeError, OSError) as exc:
        raise UpstreamError(redact(str(exc))) from None


@router.get("/events/pending")
async def list_pending_events(
    request: Request,
    supervisor: Annotated[WorkerSupervisor, Depends(_get_supervisor)],
    limit: Annotated[int, Query(ge=1, le=512)] = 100,
    includeIntents: bool = False,
) -> dict[str, list[dict[str, object]]]:
    items = await asyncio.to_thread(
        supervisor.list_pending_events, limit=limit, include_intents=includeIntents
    )
    request.state.empty_event_poll = not items
    return {"items": items}


@router.post("/events/{event_id}/ack")
async def ack_pending_event(
    event_id: UUID,
    supervisor: Annotated[WorkerSupervisor, Depends(_get_supervisor)],
) -> dict[str, bool]:
    acked = await asyncio.to_thread(supervisor.ack_event, str(event_id))
    return {"acked": acked}


@router.post("/runs/{run_id}/preview/lease", response_model=PreviewLeaseResponse)
async def acquire_run_preview_lease(
    run_id: UUID,
    payload: PreviewLeaseRequest,
    supervisor: Annotated[WorkerSupervisor, Depends(_get_supervisor)],
) -> PreviewLeaseResponse:
    lease = await supervisor.acquire_preview_lease(
        str(run_id),
        viewer_id=payload.viewerId,
        ttl_seconds=payload.ttlSeconds,
        push_base_url=payload.pushBaseUrl,
        ffmpeg_bin=payload.ffmpegBin,
    )
    if lease is None:
        raise NotFoundError("run not found", code=RuntimeErrorCode.RUN_NOT_FOUND)
    return lease


@router.delete("/runs/{run_id}/preview/lease/{viewer_id}")
async def release_run_preview_lease(
    run_id: UUID,
    viewer_id: str,
    supervisor: Annotated[WorkerSupervisor, Depends(_get_supervisor)],
) -> dict[str, object]:
    remaining = await supervisor.release_preview_lease(str(run_id), viewer_id)
    if remaining is None:
        raise NotFoundError("run not found", code=RuntimeErrorCode.RUN_NOT_FOUND)
    return {"runId": str(run_id), "viewerId": viewer_id, "activeViewers": remaining}
