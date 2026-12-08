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
from app.core.enums import RuntimeErrorCode
from app.core.errors import RuntimeDomainError
from app.diagnostics.logging import redact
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

    @application.exception_handler(RuntimeDomainError)
    async def domain_error(_request: Request, exc: RuntimeDomainError) -> JSONResponse:
        return JSONResponse(
            error_body(exc.code.value, redact(exc.message)),
            status_code=exc.status_code,
            headers=exc.headers,
        )

    @application.exception_handler(HTTPException)
    async def http_error(request: Request, exc: HTTPException) -> JSONResponse:
        codes = {
            400: RuntimeErrorCode.BAD_REQUEST,
            401: RuntimeErrorCode.UNAUTHORIZED,
            403: RuntimeErrorCode.FORBIDDEN,
            404: RuntimeErrorCode.NOT_FOUND,
            405: RuntimeErrorCode.METHOD_NOT_ALLOWED,
            409: RuntimeErrorCode.CONFLICT,
            502: RuntimeErrorCode.BAD_GATEWAY,
            503: RuntimeErrorCode.CAPACITY_EXCEEDED,
        }
        defaults = {
            400: "Invalid request",
            401: "Unauthorized",
            403: "Forbidden",
            404: "Resource not found",
            405: "Method not allowed",
            409: "Conflict",
            502: "Upstream failure",
            503: "Capacity exceeded",
        }
        detail_msg = str(exc.detail).strip() if isinstance(exc.detail, str) and exc.detail else ""
        default_msg = defaults.get(exc.status_code, "Request rejected")
        message = redact(detail_msg) if detail_msg else default_msg
        code = codes.get(exc.status_code, RuntimeErrorCode.INTERNAL_ERROR).value
        return JSONResponse(
            error_body(code, message),
            status_code=exc.status_code,
            headers=exc.headers,
        )

    @application.exception_handler(RequestValidationError)
    async def validation_error(request: Request, exc: RequestValidationError) -> JSONResponse:
        return JSONResponse(
            error_body(RuntimeErrorCode.VALIDATION_ERROR.value, "Request validation failed"),
            status_code=422,
        )

    @application.get("/health", response_model=HealthResponse, tags=["Health"])
    async def health() -> HealthResponse:
        return HealthResponse()

    return application
