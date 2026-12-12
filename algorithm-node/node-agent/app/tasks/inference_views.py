"""Read-only monitoring for node users; policy changes require node administrator rights."""

from typing import Any

from django.conf import settings
from django.http import HttpRequest, HttpResponseBase
from django.views.decorators.http import require_http_methods

from app.console.api import (
    json_response,
    parse_json_model,
    require_node_admin,
    require_node_auth,
)
from app.core.errors import ServiceUnavailableError
from app.supervision.runtime_client import RuntimeClient, RuntimeUnavailable
from app.tasks.capacity import node_capacity
from app.tasks.inference import PolicyUpdate, inference_status, save_policy


@require_http_methods(["GET", "POST"])
@require_node_auth
def inference_api(request: HttpRequest) -> HttpResponseBase:
    if request.method == "POST":
        return _save(request)
    return _snapshot(inference_status(RuntimeClient(settings.NODE)))


@require_node_admin
def _save(request: HttpRequest) -> HttpResponseBase:
    change = parse_json_model(request, PolicyUpdate)
    try:
        assert request.user.pk is not None
        return _snapshot(save_policy(RuntimeClient(settings.NODE), change, request.user.pk))
    except RuntimeUnavailable:
        raise ServiceUnavailableError("Runtime 未能确认推理配置，请恢复连接后重新核对") from None


def _snapshot(data: dict[str, Any]) -> HttpResponseBase:
    runtime = data["runtime"]
    if runtime is not None:
        runtime.update(node_capacity(runtime, settings.NODE.max_tasks))
    return json_response(data)
