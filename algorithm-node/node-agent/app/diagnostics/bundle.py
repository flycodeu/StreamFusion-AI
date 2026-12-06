import json
import logging
import sys
from datetime import datetime
from typing import Any

import django
from django.conf import settings
from django.http import HttpRequest, HttpResponse
from django.views.decorators.http import require_GET

from app.config.settings import Settings
from app.console.api import require_node_auth
from app.diagnostics.logging import redact
from app.environment import views as env_views
from app.logs.reader import list_files, read_page
from app.platform.task_sync.status import get_sync_status
from app.resources.instance import sampler
from app.tasks.inbox.repository import TaskInbox

AUDIT = logging.getLogger("streamfusion.audit")


def _recent_warnings(node: Settings, today: str, limit: int = 20) -> list[dict[str, str]]:
    try:
        files = list_files(node.work_dir / "logs", "node-agent", today)
    except (OSError, ValueError):
        return []
    entries: list[dict[str, str]] = []
    for log_file in files:
        try:
            rows, _ = read_page(log_file, None, "", "")
        except OSError:
            continue
        for row in rows:
            if row.get("level") in {"WARNING", "ERROR", "CRITICAL"}:
                entries.append(
                    {
                        "timestamp": row.get("timestamp", ""),
                        "level": row.get("level", ""),
                        "traceId": row.get("traceId", ""),
                        "message": redact(row.get("message", "")),
                    }
                )
                if len(entries) >= limit:
                    return entries
    return entries


def build_diagnostic_bundle(
    node: Settings,
    environment_report: dict[str, Any],
    resource_snapshot: dict[str, Any],
    sync_status: dict[str, Any],
    inbox_count: int,
) -> dict[str, Any]:
    tz = datetime.strptime(node.log_timezone, "%z").tzinfo
    now = datetime.now(tz)
    return {
        "generatedAt": now.strftime("%Y-%m-%d %H:%M:%S"),
        "node": {
            "environment": node.environment,
            "host": node.host,
            "port": node.port,
            "runtimePort": node.runtime_port,
            "platformMode": "平台同步" if node.platform_url else "单机模式",
            "nodeId": node.node_id,
            "nodeName": node.node_name,
            "scenarios": dict(node.scenarios),
            "tlsEnabled": bool(node.tls_cert and node.tls_key),
            "python": sys.version.split()[0],
            "django": django.get_version(),
        },
        "taskSync": {
            **sync_status,
            "inboxTaskCount": inbox_count,
        },
        "environment": environment_report,
        "resources": resource_snapshot,
        "recentWarnings": _recent_warnings(node, now.date().isoformat()),
    }


@require_GET
@require_node_auth
def export_view(request: HttpRequest) -> HttpResponse:
    node = settings.NODE
    env_report = env_views.discovery.sample(force=False)
    res_snapshot = sampler.sample(force=False)
    sync_status = get_sync_status()
    inbox_count = TaskInbox().count_configs()

    bundle = build_diagnostic_bundle(node, env_report, res_snapshot, sync_status, inbox_count)
    payload = json.dumps(bundle, ensure_ascii=False, indent=2)
    raw = payload.encode("utf-8")

    tz = datetime.strptime(node.log_timezone, "%z").tzinfo
    stamp = datetime.now(tz).strftime("%Y%m%d-%H%M%S")
    actor = str(getattr(getattr(request, "user", None), "username", "") or "-")
    AUDIT.info("action=diagnostics.export actor=%s bytes=%d result=ok", actor, len(raw))

    response = HttpResponse(raw, content_type="application/json; charset=utf-8")
    response["Content-Disposition"] = f'attachment; filename="node-diagnostics-{stamp}.json"'
    response["Cache-Control"] = "no-store"
    return response
