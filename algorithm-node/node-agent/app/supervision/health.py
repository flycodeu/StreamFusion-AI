"""Read the independent Runtime's loopback health endpoint."""

import http.client
import json
from contextlib import closing
from typing import NamedTuple


class RuntimeHealth(NamedTuple):
    http_status: int | None
    mode: str | None

    @property
    def healthy(self) -> bool:
        return self.mode is not None


def read_runtime_health(port: int, timeout: float = 0.5) -> RuntimeHealth:
    status = None
    try:
        with closing(http.client.HTTPConnection("127.0.0.1", port, timeout=timeout)) as conn:
            conn.request("GET", "/health")
            with conn.getresponse() as res:
                status = res.status
                if status == 200:
                    raw = res.read(2049)
                    if len(raw) > 2048:
                        return RuntimeHealth(status, None)
                    payload = json.loads(raw)
                    if (
                        isinstance(payload, dict)
                        and payload.get("service") == "algorithm-runtime"
                        and payload.get("status") == "UP"
                    ):
                        return RuntimeHealth(status, str(payload.get("mode", "unknown")))
    except (OSError, http.client.HTTPException, ValueError):
        pass
    return RuntimeHealth(status, None)
