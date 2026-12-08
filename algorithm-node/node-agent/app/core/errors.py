"""Structured Node Agent API exceptions converted uniformly by middleware."""

from __future__ import annotations

from django.http import JsonResponse

from app.core.enums import ErrorCode


class NodeApiError(Exception):
    """Domain/validation exception mapped directly to a JSON API error response."""

    def __init__(
        self,
        code: ErrorCode | str,
        message: str,
        *,
        status: int = 400,
    ) -> None:
        self.code = str(code)
        self.message = message
        self.status = status
        super().__init__(message)


class BadRequestError(NodeApiError):
    def __init__(self, message: str, *, code: ErrorCode | str = ErrorCode.BAD_REQUEST) -> None:
        super().__init__(code, message, status=400)


class UnauthorizedError(NodeApiError):
    def __init__(
        self,
        message: str = "请先登录节点控制台。",
        *,
        code: ErrorCode | str = ErrorCode.UNAUTHORIZED,
    ) -> None:
        super().__init__(code, message, status=401)


class ForbiddenError(NodeApiError):
    def __init__(
        self,
        message: str = "没有权限执行此操作。",
        *,
        code: ErrorCode | str = ErrorCode.FORBIDDEN,
    ) -> None:
        super().__init__(code, message, status=403)


class NotFoundError(NodeApiError):
    def __init__(
        self,
        message: str = "资源不存在",
        *,
        code: ErrorCode | str = ErrorCode.NOT_FOUND,
    ) -> None:
        super().__init__(code, message, status=404)


class ConflictError(NodeApiError):
    def __init__(self, message: str, *, code: ErrorCode | str = ErrorCode.CONFLICT) -> None:
        super().__init__(code, message, status=409)


class BadGatewayError(NodeApiError):
    def __init__(
        self,
        message: str,
        *,
        code: ErrorCode | str = ErrorCode.RUNTIME_REJECTED,
    ) -> None:
        super().__init__(code, message, status=502)


class ServiceUnavailableError(NodeApiError):
    def __init__(
        self,
        message: str,
        *,
        code: ErrorCode | str = ErrorCode.RUNTIME_UNAVAILABLE,
    ) -> None:
        super().__init__(code, message, status=503)


def to_error_response(exc: NodeApiError) -> JsonResponse:
    response = JsonResponse({"code": exc.code, "message": exc.message}, status=exc.status)
    response["Cache-Control"] = "no-store"
    return response
