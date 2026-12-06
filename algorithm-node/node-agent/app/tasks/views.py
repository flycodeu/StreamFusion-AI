from urllib.parse import urlsplit

from django.conf import settings
from django.contrib.admin import AdminSite
from django.http import HttpRequest
from django.template.response import TemplateResponse

from app.platform.task_sync.service import get_sync_status
from app.tasks.inbox.repository import TaskInbox


def overview(request: HttpRequest, *, admin_site: AdminSite) -> TemplateResponse:
    request.current_app = admin_site.name
    node = settings.NODE
    platform_origin = ""
    if node.platform_url:
        parsed = urlsplit(node.platform_url)
        if parsed.scheme and parsed.netloc:
            platform_origin = f"{parsed.scheme}://{parsed.netloc}"

    sync_status = get_sync_status()
    tasks = TaskInbox(node.work_dir / "task-inbox.sqlite3").list_configs()

    return TemplateResponse(
        request,
        "tasks/overview.html",
        {
            **admin_site.each_context(request),
            "title": "节点任务",
            "node_id": node.node_id,
            "node_name": node.node_name,
            "platform_origin": platform_origin,
            "sync_status": sync_status,
            "scenarios": sorted(node.scenarios.items()),
            "tasks": tasks,
        },
    )
