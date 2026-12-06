import logging
from collections.abc import Callable
from time import monotonic
from uuid import uuid4

from django.conf import settings
from django.http import HttpRequest, HttpResponse

from app.diagnostics.logging import TRACE_PATTERN, trace_id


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
            logging.getLogger("streamfusion.request").info(
                "method=%s route=%s status=%s durationMs=%.2f",
                request.method,
                route,
                response.status_code,
                (monotonic() - start) * 1000,
            )
            return response
        finally:
            trace_id.reset(context)
