import http.client
import json
from contextlib import closing
from typing import Any

from app.config.settings import Settings
from app.platform.transport.client import PlatformClient, RejectedRequest


def platform_snapshot(settings: Settings, instance: str) -> tuple[dict[str, Any], str | None]:
    """Both consoles read the platform's persisted report for this registered instance."""
    if not instance:
        return {"reportStatus": "PENDING"}, None
    try:
        with closing(PlatformClient(settings, instance=instance, timeout=2)) as client:
            response = json.loads(client.request("/nodes/capabilities"))
        if isinstance(response, dict) and isinstance(data := response.get("data"), dict):
            return data, None
        raise ValueError("missing report")
    except RejectedRequest as exc:
        return {"reportStatus": "UNKNOWN"}, f"无法读取平台回执 (HTTP {exc.status})"
    except (ValueError, OSError, http.client.HTTPException):
        return {"reportStatus": "UNKNOWN"}, "无法读取平台回执，请检查平台连接"
