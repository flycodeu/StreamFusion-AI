import logging

from django.conf import settings
from django.http import HttpRequest, HttpResponse
from django.views.decorators.http import require_http_methods

from app.console.api import json_response, require_node_auth
from app.core.enums import ErrorCode
from app.core.errors import BadRequestError
from app.environment.service import Environment, UnknownService

discovery = Environment(settings.NODE)
AUDIT = logging.getLogger("streamfusion.audit")


@require_http_methods(["GET", "POST"])
@require_node_auth
def probe_api(request: HttpRequest) -> HttpResponse:
    force = request.GET.get("force") == "1" or request.POST.get("force") == "1"
    service = (request.GET.get("service") or request.POST.get("service") or "").strip() or None
    try:
        report = discovery.sample(force=force, only=service)
    except UnknownService:
        raise BadRequestError("未知的探测组件名称。", code=ErrorCode.UNKNOWN_SERVICE) from None
    summary = report.get("summary") or {}
    actor = str(getattr(getattr(request, "user", None), "username", "") or "-")
    AUDIT.info(
        "action=env.probe actor=%s scope=%s ok=%s warn=%s error=%s result=ok",
        actor,
        service or "all",
        summary.get("ok", 0),
        summary.get("warn", 0),
        summary.get("error", 0),
    )
    return json_response(report)
