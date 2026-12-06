from django.http import HttpRequest, HttpResponse
from django.views.decorators.http import require_safe

from app.console.api import json_response, require_node_auth
from app.resources.instance import sampler


@require_safe
@require_node_auth
def snapshot_api(request: HttpRequest) -> HttpResponse:
    force = request.GET.get("force") == "1"
    return json_response(sampler.sample(force=force))
