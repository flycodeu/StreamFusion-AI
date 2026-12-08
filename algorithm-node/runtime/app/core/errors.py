"""Typed domain exceptions mapped centrally to HTTP responses in FastAPI."""

from __future__ import annotations

from app.core.enums import RuntimeErrorCode


class RuntimeDomainError(Exception):
    """Base domain error carrying structured code, message, and HTTP status."""

    def __init__(
        self,
        code: RuntimeErrorCode,
        message: str,
        *,
        status_code: int,
        headers: dict[str, str] | None = None,
    ) -> None:
        self.code = code
        self.message = message
        self.status_code = status_code
        self.headers = headers
        super().__init__(message)


class UnauthorizedError(RuntimeDomainError):
    def __init__(self, message: str = "Unauthorized") -> None:
        super().__init__(RuntimeErrorCode.UNAUTHORIZED, message, status_code=401)


class ForbiddenError(RuntimeDomainError):
    def __init__(
        self,
        message: str = "Forbidden",
        *,
        code: RuntimeErrorCode = RuntimeErrorCode.FORBIDDEN,
    ) -> None:
        super().__init__(code, message, status_code=403)


class NotFoundError(RuntimeDomainError):
    def __init__(
        self,
        message: str = "Resource not found",
        *,
        code: RuntimeErrorCode = RuntimeErrorCode.NOT_FOUND,
    ) -> None:
        super().__init__(code, message, status_code=404)


class ConflictError(RuntimeDomainError):
    def __init__(
        self,
        message: str = "Conflict",
        *,
        code: RuntimeErrorCode = RuntimeErrorCode.CONFLICT,
    ) -> None:
        super().__init__(code, message, status_code=409)


class CapacityError(RuntimeDomainError):
    def __init__(self, message: str = "Capacity exceeded") -> None:
        super().__init__(RuntimeErrorCode.CAPACITY_EXCEEDED, message, status_code=503)


class BadRequestError(RuntimeDomainError):
    def __init__(self, message: str = "Invalid request") -> None:
        super().__init__(RuntimeErrorCode.BAD_REQUEST, message, status_code=400)


class UpstreamError(RuntimeDomainError):
    def __init__(self, message: str = "Upstream source failure") -> None:
        super().__init__(RuntimeErrorCode.BAD_GATEWAY, message, status_code=502)
