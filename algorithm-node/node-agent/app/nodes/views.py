import json
from datetime import datetime, tzinfo
from typing import Any

from django.conf import settings
from django.http import HttpRequest, HttpResponse
from django.views.decorators.http import require_GET

from app.console.api import json_response, require_node_auth
from app.core.errors import NotFoundError
from app.nodes import sources
from app.nodes.reporting import platform_snapshot
from app.nodes.runtime import collect
from app.nodes.sources import source_address
from app.platform.task_sync.status import get_sync_status
from app.tasks.history import TaskHistory


def _node_tz() -> tzinfo:
    tz = datetime.strptime(settings.NODE.log_timezone, "%z").tzinfo
    assert tz is not None
    return tz


def _format_time(value: object, tz: tzinfo) -> str:
    if isinstance(value, datetime):
        parsed = value
    elif isinstance(value, str) and value:
        try:
            parsed = datetime.fromisoformat(value.replace("Z", "+00:00"))
        except ValueError:
            return value
    else:
        return "—"
    if parsed.tzinfo is None:
        return parsed.strftime("%Y-%m-%d %H:%M:%S")
    return parsed.astimezone(tz).strftime("%Y-%m-%d %H:%M:%S")


def _page_param(request: HttpRequest) -> int:
    try:
        return max(1, min(int(request.GET.get("page", "1")), 1_000_000))
    except ValueError:
        return 1


@require_GET
@require_node_auth
def registry_api(request: HttpRequest) -> HttpResponse:
    node = settings.NODE
    tz = _node_tz()
    page_num = _page_param(request)
    rows, has_more = sources.page(page_num)
    serialized_sources: list[dict[str, Any]] = []
    for row in rows:
        serialized_sources.append(
            {
                "sourceKey": str(row.get("source_key") or ""),
                "nodeId": str(row.get("node_id") or ""),
                "address": str(row.get("address") or ""),
                "firstConnectedAt": _format_time(row.get("first_connected_at"), tz),
                "lastSyncAt": _format_time(row.get("last_sync_at"), tz),
            }
        )
    sync = get_sync_status()
    if node.platform_url:
        shared, read_error = platform_snapshot(node, sync["instanceId"])
        sync.update(
            reportStatus=shared["reportStatus"],
            readError=read_error,
            reportedAt=shared.get("reportedAt"),
            connectionState=shared.get("connectionState"),
        )
        scenarios = shared.get("scenarios") or {}
        cap = shared.get("capability")
        counts = shared.get("assignmentCounts")
    else:
        scenarios, cap = collect(node)
        counts = None
        sync.update(reportStatus="LOCAL", readError=None, reportedAt=None, connectionState=None)
    if cap is not None:
        cap = {**cap, "sampledAtDisplay": _format_time(cap.get("sampledAt"), tz)}
    return json_response(
        {
            "node": {
                "id": node.node_id,
                "name": node.node_name,
                "host": node.host,
                "port": node.port,
                "platform": source_address(node) if node.platform_url else "",
                "scenarios": scenarios,
            },
            "sources": serialized_sources,
            "page": page_num,
            "hasPrevious": page_num > 1,
            "hasNext": has_more,
            "capability": cap,
            "sync": sync,
            "assignmentCounts": counts,
        }
    )


def _clean_text(value: object) -> str | None:
    if isinstance(value, str):
        cleaned = value.strip()
        if cleaned:
            return cleaned
    return None


def _extract_resolution(value: object) -> dict[str, int] | None:
    if not isinstance(value, dict):
        return None
    width = value.get("width")
    height = value.get("height")
    if (
        isinstance(width, int)
        and not isinstance(width, bool)
        and isinstance(height, int)
        and not isinstance(height, bool)
        and width > 0
        and height > 0
    ):
        return {"width": width, "height": height}
    return None


def _extract_spec_summary(raw_spec: object) -> dict[str, Any]:
    empty: dict[str, Any] = {
        "taskName": None,
        "runMode": None,
        "deviceName": None,
        "cameraName": None,
        "streamUsage": None,
        "sourceResolution": None,
        "referenceResolution": None,
        "inferenceResolution": None,
        "scenarioNames": [],
    }
    if not isinstance(raw_spec, str) or not raw_spec.strip():
        return empty
    try:
        parsed = json.loads(raw_spec)
    except ValueError:
        return empty
    if not isinstance(parsed, dict):
        return empty

    camera = parsed.get("camera")
    cam_dict = camera if isinstance(camera, dict) else {}
    stream_usage = _clean_text(cam_dict.get("streamUsage"))
    if stream_usage and stream_usage.upper() == "UNKNOWN":
        stream_usage = None

    scenario_names: list[str] = []
    seen_scenarios: set[str] = set()
    raw_scenarios = parsed.get("scenarios")
    if isinstance(raw_scenarios, list):
        for entry in raw_scenarios:
            if not isinstance(entry, dict):
                continue
            name = _clean_text(entry.get("scenarioName")) or _clean_text(entry.get("scenarioCode"))
            if name and name not in seen_scenarios:
                seen_scenarios.add(name)
                scenario_names.append(name)

    return {
        "taskName": _clean_text(parsed.get("taskName")),
        "runMode": _clean_text(parsed.get("runMode")),
        "deviceName": _clean_text(cam_dict.get("deviceName")),
        "cameraName": _clean_text(cam_dict.get("cameraName")),
        "streamUsage": stream_usage,
        "sourceResolution": _extract_resolution(cam_dict.get("sourceResolution")),
        "referenceResolution": _extract_resolution(cam_dict.get("referenceFrame")),
        "inferenceResolution": _extract_resolution(parsed.get("inferenceResolution")),
        "scenarioNames": scenario_names,
    }


@require_GET
@require_node_auth
def history_api(request: HttpRequest) -> HttpResponse:
    tz = _node_tz()
    page_num = _page_param(request)
    rows = TaskHistory().page(page_num)
    visible = rows[:25]
    addresses = sources.address_map({str(r["source"]) for r in visible})
    items: list[dict[str, Any]] = []
    for row in visible:
        digest = str(row["digest"])
        summary = _extract_spec_summary(row.get("spec"))
        items.append(
            {
                "source": str(row["source"]),
                "originAddress": addresses.get(str(row["source"])) or str(row["source"]),
                "assignmentId": str(row["assignment_id"]),
                "version": int(row["version"]),
                "taskId": str(row["task_id"]),
                "epoch": int(row["epoch"]),
                "digest": digest,
                "digestShort": digest[:12],
                "state": str(row["state"]),
                "receivedAt": _format_time(row.get("received_at"), tz),
                "stoppedAt": (
                    _format_time(row.get("stopped_at"), tz) if row.get("stopped_at") else None
                ),
                **summary,
            }
        )
    return json_response(
        {
            "items": items,
            "page": page_num,
            "hasPrevious": page_num > 1,
            "hasNext": len(rows) > 25,
        }
    )


@require_GET
@require_node_auth
def spec_api(request: HttpRequest, source: str, assignment: str, version: int) -> HttpResponse:
    content = TaskHistory(source).spec(assignment, version)
    if content is None:
        raise NotFoundError("未找到任务快照记录。")
    response = HttpResponse(content, content_type="text/plain; charset=utf-8")
    response["Cache-Control"] = "no-store"
    return response
