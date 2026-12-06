import logging
from typing import Any

from django.conf import settings
from django.contrib.admin import AdminSite
from django.http import HttpRequest, JsonResponse
from django.template.response import TemplateResponse
from django.views.decorators.http import require_http_methods

from app.console.templatetags.node_display import DETAIL_LABELS
from app.environment.service import Environment, UnknownService

discovery = Environment(settings.NODE)
AUDIT = logging.getLogger("streamfusion.audit")

GROUPS: tuple[tuple[str, str], ...] = (
    ("runtime", "运行核心"),
    ("media", "流媒体引擎"),
    ("storage", "数据与存储"),
)

SERVICE_ICONS: dict[str, str] = {
    "node": "dns",
    "runtime": "memory",
    "zlm": "live_tv",
    "ffmpeg": "movie",
    "gstreamer": "graphic_eq",
    "mysql": "database",
    "redis": "bolt",
    "seaweedfs": "cloud_queue",
}

RING_CIRCUMFERENCE = 175.93


def _build_dashboard_context(report: dict[str, Any]) -> dict[str, Any]:
    services: list[dict[str, Any]] = list(report.get("services") or [])
    summary: dict[str, Any] = dict(report.get("summary") or {})

    total = int(summary.get("total", len(services)) or 0)
    ok = int(summary.get("ok", 0) or 0)
    warn = int(summary.get("warn", 0) or 0)
    error = int(summary.get("error", 0) or 0)

    ready_pct = round(ok * 100 / total) if total else 0
    ring_offset = round(RING_CIRCUMFERENCE * (1 - ready_pct / 100), 2)

    if error > 0:
        hero_level = "error"
        hero_title = "存在异常依赖"
    elif ok == total and total > 0:
        hero_level = "ok"
        hero_title = "节点全部就绪"
    elif warn > 0:
        hero_level = "warn"
        hero_title = "节点部分就绪"
    else:
        hero_level = "partial"
        hero_title = "节点部分就绪"

    def _display_name(svc: dict[str, Any]) -> str:
        key = str(svc.get("key") or "")
        if key == "node":
            return "本机环境"
        return str(svc.get("name") or key or "未命名组件")

    alert_names = [
        _display_name(svc) for svc in services if str(svc.get("level") or "") in {"error", "warn"}
    ]
    muted_names = [_display_name(svc) for svc in services if str(svc.get("level") or "") == "muted"]

    if alert_names:
        hero_note = f"异常/待处理：{'、'.join(alert_names)}"
    elif muted_names:
        hero_note = f"未配置：{'、'.join(muted_names)}"
    else:
        hero_note = "全部依赖连接正常"

    groups: list[dict[str, Any]] = []
    for grp_key, grp_label in GROUPS:
        grp_services: list[dict[str, Any]] = []
        for svc in services:
            if svc.get("category") != grp_key:
                continue
            key = str(svc.get("key") or "")
            grp_services.append(
                {
                    **svc,
                    "display_name": _display_name(svc),
                    "icon": SERVICE_ICONS.get(key, "extension"),
                }
            )
        grp_ok = sum(1 for item in grp_services if item.get("level") == "ok")
        groups.append(
            {
                "key": grp_key,
                "label": grp_label,
                "ok": grp_ok,
                "total": len(grp_services),
                "services": grp_services,
            }
        )

    return {
        "total": total,
        "ok": ok,
        "warn": warn,
        "error": error,
        "ready_pct": ready_pct,
        "ring_offset": ring_offset,
        "hero_level": hero_level,
        "hero_title": hero_title,
        "hero_note": hero_note,
        "groups": groups,
    }


def overview(request: HttpRequest, *, admin_site: AdminSite) -> TemplateResponse:
    request.current_app = admin_site.name
    force = request.GET.get("force") == "1"
    report = discovery.sample(force=force)
    return TemplateResponse(
        request,
        "environment/overview.html",
        {
            **admin_site.each_context(request),
            "title": "环境配置",
            "report": report,
            "dashboard": _build_dashboard_context(report),
            "detail_labels": DETAIL_LABELS,
        },
    )


@require_http_methods(["GET", "POST"])
def probe_api(request: HttpRequest) -> JsonResponse:
    force = request.GET.get("force") == "1" or request.POST.get("force") == "1"
    service = (request.GET.get("service") or request.POST.get("service") or "").strip() or None
    try:
        report = discovery.sample(force=force, only=service)
    except UnknownService:
        return JsonResponse({"error": "UNKNOWN_SERVICE"}, status=400)
    summary = report.get("summary") or {}
    actor = str(getattr(getattr(request, "user", None), "username", "") or "-")
    AUDIT.info(
        "action=env.probe actor=%s scope=%s ok=%s warn=%s error=%s result=ok",
        actor,
        service or "all",
        summary.get("ok", 0),
        summary.get("warn", 0),
        summary.get("error", 0),
    )
    response = JsonResponse(report)
    response["Cache-Control"] = "no-store"
    return response
