from django.conf import settings
from django.http import HttpRequest, JsonResponse
from django.urls import path
from django.views.decorators.http import require_safe
from django.views.generic import RedirectView

from app.console.site import site


@require_safe
def health(request: HttpRequest) -> JsonResponse:
    return JsonResponse(
        {
            "status": "UP",
            "service": "node-agent",
            "mode": "platform-sync" if settings.NODE.platform_url else "skeleton",
        }
    )


urlpatterns = [
    path("", RedirectView.as_view(pattern_name="admin:index")),
    path("health", health, name="health"),
    path("node/", site.urls),
]
