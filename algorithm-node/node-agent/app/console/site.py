import platform
from functools import partial
from time import monotonic
from typing import Any

from django.conf import settings
from django.core.cache import cache
from django.http import HttpRequest, HttpResponse
from django.template.response import TemplateResponse
from django.urls import URLPattern, URLResolver, path
from unfold.sites import UnfoldAdminSite

from app.accounts.admin import AccountAdmin
from app.accounts.models import NodeUser
from app.diagnostics import bundle as diagnostic_bundle
from app.environment.views import overview, probe_api
from app.logs import views as log_views
from app.resources.instance import sampler
from app.resources.views import snapshot_api
from app.tasks import views as task_views


def can_manage_accounts(request: HttpRequest) -> bool:
    return bool(request.user.is_active and request.user.is_superuser)


def environment_badge(request: HttpRequest) -> tuple[str, str]:
    env = settings.NODE.environment.lower()
    variants = {
        "local": "info",
        "dev": "info",
        "test": "warning",
        "staging": "warning",
        "prod": "danger",
    }
    return env.upper(), variants.get(env, "info")


class NodeSite(UnfoldAdminSite):
    index_template = "resources/dashboard.html"

    def login(
        self, request: HttpRequest, extra_context: dict[str, Any] | None = None
    ) -> HttpResponse:
        if request.method == "POST":
            key = f"node-login:{int(monotonic()) // 60}"
            cache.add(key, 0, timeout=120)
            if cache.incr(key) > 60:
                return TemplateResponse(
                    request,
                    "429_rate_limit.html",
                    self.each_context(request),
                    status=429,
                )
        return super().login(request, extra_context)

    def each_context(self, request: HttpRequest) -> dict[str, Any]:
        node = settings.NODE
        return {
            **super().each_context(request),
            "node_environment": node.environment,
            "node_host": platform.node(),
            "node_runtime_healthy": sampler.latest_runtime_healthy(),
            "node_platform_mode": "平台同步" if node.platform_url else "单机模式",
            "node_tls_enabled": bool(node.tls_cert and node.tls_key),
        }

    def get_urls(self) -> list[URLPattern | URLResolver]:
        return [
            path(
                "tasks/",
                self.admin_view(partial(task_views.overview, admin_site=self)),
                name="node_tasks",
            ),
            path(
                "api/diagnostics/export/",
                self.admin_view(diagnostic_bundle.export_view),
                name="diagnostics_export",
            ),
            path(
                "logs/",
                self.admin_view(partial(log_views.overview, admin_site=self)),
                name="node_logs",
            ),
            path("logs/download/", self.admin_view(log_views.download), name="node_log_download"),
            path(
                "environment/",
                self.admin_view(partial(overview, admin_site=self)),
                name="environment",
            ),
            path(
                "api/resources/snapshot/",
                self.admin_view(snapshot_api),
                name="resources_snapshot",
            ),
            path(
                "api/environment/probe/",
                self.admin_view(probe_api),
                name="environment_probe",
            ),
            *super().get_urls(),
        ]


site = NodeSite(name="admin")
site.register(NodeUser, AccountAdmin)
