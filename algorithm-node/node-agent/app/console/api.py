import json
from collections.abc import Callable
from functools import wraps
from typing import Any

from django.http import HttpRequest, HttpResponseBase, JsonResponse
from pydantic import BaseModel

from app.core.enums import ErrorCode
from app.core.errors import BadRequestError


def json_response(data: dict[str, Any], status: int = 200) -> JsonResponse:
    response = JsonResponse(data, status=status)
    response["Cache-Control"] = "no-store"
    return response


def json_error(code: ErrorCode | str, message: str, status: int) -> JsonResponse:
    return json_response({"code": str(code), "message": message}, status=status)


def parse_json_body(request: HttpRequest, max_bytes: int = 65536) -> dict[str, Any]:
    raw = request.body
    if len(raw) > max_bytes:
        raise ValueError("Request body too large")
    try:
        parsed = json.loads(raw.decode("utf-8")) if raw else {}
    except (UnicodeDecodeError, ValueError) as exc:
        raise ValueError("Invalid JSON") from exc
    if not isinstance(parsed, dict):
        raise ValueError("JSON object expected")
    return parsed


def parse_json_model[ModelT: BaseModel](
    request: HttpRequest,
    model_cls: type[ModelT],
    *,
    max_bytes: int = 65536,
    allow_empty: bool = False,
) -> ModelT:
    """Parse JSON request body into a Pydantic v2 model, raising NodeApiError on failure."""
    if not request.body and allow_empty:
        return model_cls.model_validate({})
    try:
        raw_obj = parse_json_body(request, max_bytes=max_bytes)
    except ValueError as exc:
        raise BadRequestError(str(exc), code=ErrorCode.BAD_JSON) from None
    return model_cls.model_validate(raw_obj)


def csrf_failure(request: HttpRequest, reason: str = "") -> JsonResponse:
    return json_error(
        ErrorCode.CSRF_INVALID, "请求安全校验已失效，请刷新页面后重试。", status=403
    )


def require_node_auth[**P](
    view: Callable[P, HttpResponseBase],
) -> Callable[P, HttpResponseBase]:
    @wraps(view)
    def wrapped(*args: P.args, **kwargs: P.kwargs) -> HttpResponseBase:
        request = args[0]
        assert isinstance(request, HttpRequest)
        user = request.user
        if not user.is_authenticated or not user.is_active or not user.is_staff:
            return json_error(ErrorCode.UNAUTHORIZED, "请先登录节点控制台。", status=401)
        return view(*args, **kwargs)

    return wrapped


def require_node_admin[**P](
    view: Callable[P, HttpResponseBase],
) -> Callable[P, HttpResponseBase]:
    @wraps(view)
    def wrapped(*args: P.args, **kwargs: P.kwargs) -> HttpResponseBase:
        request = args[0]
        assert isinstance(request, HttpRequest)
        user = request.user
        if not user.is_authenticated or not user.is_active or not user.is_staff:
            return json_error(ErrorCode.UNAUTHORIZED, "请先登录节点控制台。", status=401)
        if not user.is_superuser:
            return json_error(ErrorCode.FORBIDDEN, "需要节点管理员权限。", status=403)
        return view(*args, **kwargs)

    return wrapped
