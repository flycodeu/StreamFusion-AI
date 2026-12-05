import http.client
import json
from contextlib import closing
from urllib.parse import urlencode


def version(host: str, port: int, tls: bool, secret: str) -> tuple[str, str | None]:
    client = http.client.HTTPSConnection if tls else http.client.HTTPConnection
    body = urlencode({"secret": secret}) if secret else ""
    try:
        with closing(client(host, port, timeout=2)) as conn:
            conn.request(
                "POST",
                "/index/api/version",
                body=body,
                headers={"Content-Type": "application/x-www-form-urlencoded"},
            )
            with conn.getresponse() as response:
                if response.status != 200:
                    return "版本接口不可用", None
                raw = response.read(8193)
            if len(raw) > 8192:
                return "版本响应过大", None
            result = json.loads(raw)
            if not isinstance(result, dict):
                return "版本响应无效", None
            if result.get("code") == -100:
                return "版本接口需要认证", None
            data = result.get("data")
            if result.get("code") != 0 or not isinstance(data, dict):
                return "版本响应无效", None
            value = data.get("version") or data.get("commitHash")
            if not isinstance(value, str) or not 0 < len(value) <= 128 or not value.isprintable():
                return "缺少版本字段", None
            return "版本接口正常", value
    except (OSError, ValueError, http.client.HTTPException):
        return "版本接口不可用", None
