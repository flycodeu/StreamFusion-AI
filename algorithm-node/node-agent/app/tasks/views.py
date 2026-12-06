from django.conf import settings
from django.http import HttpRequest, HttpResponse
from django.views.decorators.http import require_GET

from app.console.api import json_response, require_node_auth
from app.nodes.sources import source_key
from app.tasks.inbox.repository import TaskInbox


@require_GET
@require_node_auth
def tasks_api(request: HttpRequest) -> HttpResponse:
    node = settings.NODE
    tasks = TaskInbox(source_key(node)).list_configs(log_timezone=node.log_timezone)
    return json_response({"items": tasks, "total": len(tasks)})
