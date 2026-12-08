import logging
from collections.abc import Callable
from time import monotonic
from uuid import uuid4

from django.conf import settings
from django.http import HttpRequest, HttpResponse
from pydantic import ValidationError as PydanticValidationError

from app.core.enums import ErrorCode
from app.core.errors import NodeApiError, to_error_response
from app.diagnostics.logging import TRACE_PATTERN, trace_id

ACCESS_LOG = logging.getLogger("streamfusion.request")
_SAFE_GET_KEYS = (
    "service",
    "day",
    "file",
    "level",
    "q",
    "force",
    "before",
    "page",
    "role",
    "status",
    "is_active__exact",
    "is_superuser__exact",
)
_SAFE_POST_KEYS = ("action", "username", "service", "force", "is_active", "is_superuser")


def _client_ip(request: HttpRequest) -> str:
    return str(request.META.get("REMOTE_ADDR") or "-")


def _actor(request: HttpRequest) -> str:
    user = getattr(request, "user", None)
    if user is not None and getattr(user, "is_authenticated", False):
        return str(getattr(user, "username", "") or "-")
    return "anonymous"


def _clean_param(value: object) -> str:
    text = " ".join(str(value).split())
    return text[:48] if text else "-"


def _safe_params(request: HttpRequest) -> str:
    pairs: list[str] = []
    for key in _SAFE_GET_KEYS:
        val = request.GET.get(key)
        if val not in (None, ""):
            pairs.append(f"{key}={_clean_param(val)}")
    if request.method == "POST":
        for key in _SAFE_POST_KEYS:
            val = request.POST.get(key)
            if val not in (None, ""):
                pairs.append(f"{key}={_clean_param(val)}")
    return ",".join(pairs) if pairs else "-"


class RequestLog:
    def __init__(self, get_response: Callable[[HttpRequest], HttpResponse]) -> None:
        self.get_response = get_response

    def __call__(self, request: HttpRequest) -> HttpResponse:
        incoming = request.headers.get("X-Trace-Id", "")
        current = incoming if TRACE_PATTERN.fullmatch(incoming) else uuid4().hex
        context = trace_id.set(current)
        start = monotonic()
        try:
            response = self.get_response(request)
            response["X-Trace-Id"] = current
            static_url = settings.STATIC_URL or ""
            if request.resolver_match:
                route = request.resolver_match.route
            elif static_url and request.path.startswith(static_url):
                route = "<static>"
            else:
                route = "<unmatched>"
            duration_ms = (monotonic() - start) * 1000
            if route == "<static>":
                ACCESS_LOG.info(
                    "method=%s route=%s status=%s durationMs=%.2f",
                    request.method,
                    route,
                    response.status_code,
                    duration_ms,
                )
                return response

            status = response.status_code
            level = (
                logging.ERROR
                if status >= 500
                else logging.WARNING
                if status >= 400
                else logging.INFO
            )
            size = "stream" if getattr(response, "streaming", False) else str(len(response.content))
            ACCESS_LOG.log(
                level,
                "method=%s route=%s user=%s ip=%s params=%s status=%s bytes=%s durationMs=%.2f",
                request.method,
                route,
                _actor(request),
                _client_ip(request),
                _safe_params(request),
                status,
                size,
                duration_ms,
            )
            return response
        finally:
            trace_id.reset(context)


class ApiExceptionMiddleware:
    """Translate NodeApiError / Pydantic ValidationError into uniform JSON error responses."""

    def __init__(self, get_response: Callable[[HttpRequest], HttpResponse]) -> None:
        self.get_response = get_response

    def __call__(self, request: HttpRequest) -> HttpResponse:
        return self.get_response(request)

    def process_exception(
        self, _request: HttpRequest, exception: Exception
    ) -> HttpResponse | None:
        if isinstance(exception, NodeApiError):
            return to_error_response(exception)
        if isinstance(exception, PydanticValidationError):
            first_msg = "请求参数格式无效"
            errors = exception.errors()
            if errors:
                raw_msg = str(errors[0].get("msg") or "")
                first_msg = raw_msg.removeprefix("Value error, ").strip() or first_msg
            return to_error_response(
                NodeApiError(ErrorCode.INVALID_PARAMS, first_msg, status=400)
            )
        return None
