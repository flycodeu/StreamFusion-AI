"""algorithm-runtime local control plane and worker process supervisor."""

import logging
from collections.abc import AsyncIterator, Callable
from contextlib import asynccontextmanager
from typing import Literal

from fastapi import FastAPI, Request
from fastapi.exceptions import RequestValidationError
from pydantic import BaseModel
from starlette.exceptions import HTTPException
from starlette.responses import JSONResponse

from app.capabilities import router as capabilities_router
from app.observability import (
    RequestLoggingMiddleware,
    configure_logging,
    error_body,
    restore_logging,
)
from app.settings import Settings
from app.worker.protocol import StartRunRequest
from app.worker.router import router as worker_router
from app.worker.supervisor import WorkerSupervisor


class HealthResponse(BaseModel):
    status: Literal["UP"] = "UP"
    service: Literal["algorithm-runtime"] = "algorithm-runtime"
    mode: Literal["worker"] = "worker"


def create_app(
    settings: Settings | None = None,
    *,
    worker_command_factory: Callable[[StartRunRequest], list[str]] | None = None,
    worker_backoff_base_seconds: float = 1.0,
) -> FastAPI:
    config = settings if settings is not None else Settings()
    supervisor = WorkerSupervisor(
        config,
        command_factory=worker_command_factory,
        backoff_base_seconds=worker_backoff_base_seconds,
    )

    @asynccontextmanager
    async def lifespan(application: FastAPI) -> AsyncIterator[None]:
        previous = configure_logging(
            "algorithm-runtime",
            config.work_dir,
            config.log_level,
            config.log_max_bytes,
            config.log_backups,
            config.log_timezone,
            config.log_retention_days,
        )
        logger = logging.getLogger("streamfusion.lifecycle")
        supervisor.start()
        logger.info(
            "Service started mode=worker environment=%s listen=%s:%s",
            config.environment,
            config.host,
            config.port,
        )
        try:
            yield
        finally:
            logger.info("Service stopping")
            await supervisor.shutdown()
            restore_logging(previous)

    application = FastAPI(
        title="StreamFusion algorithm-runtime",
        version="0.1.0",
        lifespan=lifespan,
        docs_url="/docs" if config.docs_enabled else None,
        redoc_url=None,
        openapi_url="/openapi.json" if config.docs_enabled else None,
    )
    application.state.settings = config
    application.state.supervisor = supervisor
    application.add_middleware(RequestLoggingMiddleware)
    application.include_router(capabilities_router)
    application.include_router(worker_router)

    @application.exception_handler(HTTPException)
    async def http_error(request: Request, exc: HTTPException) -> JSONResponse:
        codes = {
            401: "UNAUTHORIZED",
            404: "NOT_FOUND",
            405: "METHOD_NOT_ALLOWED",
            409: "CONFLICT",
            503: "CAPACITY_EXCEEDED",
        }
        messages = {
            401: "Unauthorized",
            404: "Resource not found",
            405: "Method not allowed",
            409: "Conflict",
            503: "Capacity exceeded",
        }
        return JSONResponse(
            error_body(
                codes.get(exc.status_code, "HTTP_ERROR"),
                messages.get(exc.status_code, "Request rejected"),
            ),
            status_code=exc.status_code,
            headers=exc.headers,
        )

    @application.exception_handler(RequestValidationError)
    async def validation_error(request: Request, exc: RequestValidationError) -> JSONResponse:
        return JSONResponse(
            error_body("VALIDATION_ERROR", "Request validation failed"), status_code=422
        )

    @application.get("/health", response_model=HealthResponse, tags=["Health"])
    async def health() -> HealthResponse:
        return HealthResponse()

    return application
