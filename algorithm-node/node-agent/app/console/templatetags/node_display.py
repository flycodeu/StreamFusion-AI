from typing import Any

from django import template

register = template.Library()


@register.filter
def gib(value: Any) -> str:
    if value is None or value == "":
        return "—"
    try:
        return f"{float(value) / 1024:.1f}"
    except (ValueError, TypeError):
        return "—"


@register.filter
def kbps(value: Any) -> str:
    if value is None or value == "":
        return "—"
    try:
        num = float(value)
    except (ValueError, TypeError):
        return "—"
    if num >= 1024:
        return f"{num / 1024:.2f} MB/s"
    return f"{num:.1f} KB/s"


@register.filter
def uptime(value: Any) -> str:
    if value is None or value == "":
        return "—"
    try:
        secs = max(0, int(value))
    except (ValueError, TypeError):
        return "—"
    days, rem = divmod(secs, 86400)
    hours, rem = divmod(rem, 3600)
    minutes, seconds = divmod(rem, 60)
    if days > 0:
        return f"{days}d {hours}h"
    if hours > 0:
        return f"{hours}h {minutes}m"
    if minutes > 0:
        return f"{minutes}m {seconds}s"
    return f"{seconds}s"


@register.filter
def level_class(value: Any) -> str:
    mapping = {
        "ok": "is-ok",
        "warn": "is-warn",
        "error": "is-error",
        "muted": "is-muted",
        "neutral": "is-neutral",
    }
    return mapping.get(str(value or "neutral"), "is-neutral")


@register.filter
def meter_tone(value: Any) -> str:
    try:
        num = float(value)
    except (ValueError, TypeError):
        return "is-ok"
    if num >= 90:
        return "is-danger"
    if num >= 75:
        return "is-warn"
    return "is-ok"


@register.filter
def reading(value: Any) -> str:
    if value is None or value == "":
        return "—"
    if isinstance(value, bool):
        return "是" if value else "否"
    if isinstance(value, dict):
        return " · ".join(f"{k} {reading(v)}" for k, v in value.items()) or "—"
    if isinstance(value, list):
        return " · ".join(map(reading, value)) or "—"
    return str(value)


DETAIL_LABELS: dict[str, str] = {
    "host": "地址",
    "port": "端口",
    "database": "数据库",
    "path": "文件路径",
    "version": "版本",
    "bucket": "存储桶",
    "tlsCA": "配置 CA",
    "tls": "TLS",
    "error": "诊断",
    "configuredPorts": "配置端口",
    "tcpReachable": "TCP 可达",
    "httpEndpointPort": "探测端口",
    "apiState": "接口状态",
    "candidates": "候选配置",
    "pythonVersion": "Python 版本",
    "environment": "运行环境",
    "workDir": "工作目录",
    "writable": "目录可写",
    "tlsEnabled": "控制台 HTTPS",
    "platformMode": "运行模式",
    "nodeId": "节点 ID",
    "gpuDetected": "NVIDIA GPU",
    "runtimeMode": "Runtime 模式",
    "httpStatus": "HTTP 状态",
    "latencyMs": "探测耗时",
}


@register.filter
def detail_label(key: str) -> str:
    return DETAIL_LABELS.get(key, key)
