from django.conf import settings
from django.http import HttpRequest, JsonResponse
from django.urls import path, re_path
from django.views.decorators.http import require_safe
from django.views.generic import RedirectView

from app.accounts import views as account_views
from app.console.views import spa_entry
from app.diagnostics import bundle as diagnostic_bundle
from app.environment import views as env_views
from app.logs import views as log_views
from app.nodes import views as node_views
from app.resources import views as resource_views
from app.tasks import views as task_views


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
    path("", RedirectView.as_view(url="/node/")),
    path("health", health, name="health"),
    path("node/api/auth/csrf/", account_views.api_auth_csrf, name="api_auth_csrf"),
    path("node/api/auth/session/", account_views.api_auth_session, name="api_auth_session"),
    path("node/api/auth/login/", account_views.api_auth_login, name="api_auth_login"),
    path("node/api/auth/logout/", account_views.api_auth_logout, name="api_auth_logout"),
    path("node/api/auth/password/", account_views.api_auth_password, name="api_auth_password"),
    path(
        "node/api/resources/snapshot/",
        resource_views.snapshot_api,
        name="api_resources_snapshot",
    ),
    path("node/api/tasks/", task_views.tasks_api, name="api_tasks"),
    path("node/api/nodes/registry/", node_views.registry_api, name="api_node_registry"),
    path("node/api/nodes/history/", node_views.history_api, name="api_node_history"),
    path(
        "node/api/nodes/history/<slug:source>/<slug:assignment>/<int:version>/spec/",
        node_views.spec_api,
        name="api_node_history_spec",
    ),
    path("node/api/environment/probe/", env_views.probe_api, name="api_environment_probe"),
    path("node/api/logs/", log_views.logs_api, name="api_logs"),
    path("node/api/logs/download/", log_views.download, name="api_log_download"),
    path(
        "node/api/diagnostics/export/",
        diagnostic_bundle.export_view,
        name="api_diagnostics_export",
    ),
    path("node/api/accounts/", account_views.api_accounts, name="api_accounts"),
    path(
        "node/api/accounts/<int:user_id>/",
        account_views.api_account_detail,
        name="api_account_detail",
    ),
    path(
        "node/api/accounts/<int:user_id>/password/",
        account_views.api_account_password,
        name="api_account_password",
    ),
    path(
        "node/api/accounts/actions/revoke-sessions/",
        account_views.api_accounts_revoke,
        name="api_accounts_revoke",
    ),
    path(
        "node/api/accounts/actions/unlock/",
        account_views.api_accounts_unlock,
        name="api_accounts_unlock",
    ),
    path("node/", spa_entry, name="spa_index"),
    re_path(r"^node/(?!api/|static/).*$", spa_entry, name="spa_fallback"),
]
