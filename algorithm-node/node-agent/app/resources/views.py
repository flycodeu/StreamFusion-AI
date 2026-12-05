from typing import Any

from django.http import HttpRequest, JsonResponse
from django.views.decorators.http import require_safe

from app.resources.instance import sampler


def dashboard(request: HttpRequest, context: dict[str, Any]) -> dict[str, Any]:
    return {**context, "title": "资源总览", "sample": sampler.sample()}


@require_safe
def snapshot_api(request: HttpRequest) -> JsonResponse:
    force = request.GET.get("force") == "1"
    response = JsonResponse(sampler.sample(force=force))
    response["Cache-Control"] = "no-store"
    return response
