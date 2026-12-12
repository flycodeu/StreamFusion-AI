from django.conf import settings
from django.http import HttpRequest, JsonResponse
from django.urls import path, re_path
from django.views.decorators.http import require_safe
from django.views.generic import RedirectView

from app.accounts import views as account_views
from app.console.views import spa_entry
from app.diagnostics import bundle as diagnostic_bundle
from app.environment import views as env_views
from app.event_records import views as event_views
from app.logs import views as log_views
from app.nodes import views as node_views
from app.resources import views as resource_views
from app.tasks import inference_views, preview_views
from app.tasks import views as task_views
from app.tasks.local import views as local_task_views
from app.tasks.platform_preview import platform_preview_api, platform_preview_whep_api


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
    re_path(
        r"^internal/platform/v1/previews/(?P<viewer_id>[0-9a-f]{64})/"
        r"(?P<playback_key>[0-9a-f]{32})/whep/$",
        platform_preview_whep_api,
    ),
    re_path(
        r"^internal/platform/v1/runs/(?P<run_id>[0-9a-f]{8}(?:-[0-9a-f]{4}){3}-[0-9a-f]{12})/"
        r"preview/(?P<viewer_id>[0-9a-f]{64})/$",
        platform_preview_api,
    ),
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
    path("node/api/inference/", inference_views.inference_api, name="api_inference"),
    path("node/api/tasks/", task_views.tasks_api, name="api_tasks"),
    path("node/api/local-tasks/", local_task_views.local_tasks_api, name="api_local_tasks"),
    path(
        "node/api/local-tasks/catalog/",
        local_task_views.catalog_api,
        name="api_local_tasks_catalog",
    ),
    path(
        "node/api/local-tasks/probe/",
        local_task_views.probe_api,
        name="api_local_tasks_probe",
    ),
    path(
        "node/api/local-tasks/upload/",
        local_task_views.upload_video_api,
        name="api_local_tasks_upload",
    ),
    path(
        "node/api/local-tasks/media/<str:file_token>/",
        local_task_views.local_media_stream_api,
        name="api_local_tasks_media",
    ),
    path(
        "node/api/local-tasks/<int:task_id>/",
        local_task_views.local_task_detail_api,
        name="api_local_task_detail",
    ),
    path(
        "node/api/local-tasks/<int:task_id>/video/",
        local_task_views.local_task_video_api,
        name="api_local_task_video",
    ),
    path(
        "node/api/local-tasks/<int:task_id>/start/",
        local_task_views.local_task_start_api,
        name="api_local_task_start",
    ),
    path(
        "node/api/local-tasks/<int:task_id>/stop/",
        local_task_views.local_task_stop_api,
        name="api_local_task_stop",
    ),
    path(
        "node/api/runs/<uuid:run_id>/preview/lease/",
        preview_views.preview_lease_api,
        name="api_run_preview_lease",
    ),
    path(
        "node/api/runs/<uuid:run_id>/preview/lease/<str:viewer_id>/",
        preview_views.preview_lease_release_api,
        name="api_run_preview_release",
    ),
    path(
        "node/api/runs/<uuid:run_id>/preview/webrtc/",
        preview_views.preview_webrtc_api,
        name="api_run_preview_webrtc",
    ),
    path("node/api/events/", event_views.events_api, name="api_events"),
    path(
        "node/api/events/images/retry-failed/",
        event_views.retry_failed_images_api,
        name="api_event_images_retry_failed",
    ),
    path(
        "node/api/events/images/<uuid:image_id>/",
        event_views.event_image_api,
        name="api_event_image",
    ),
    path(
        "node/api/events/images/<uuid:image_id>/retry/",
        event_views.retry_event_image_api,
        name="api_event_image_retry",
    ),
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
