import http.client
import json
from threading import Lock
from urllib.parse import urlsplit
from uuid import uuid4

from app.config.settings import Settings
from app.platform.task_sync.models import Assignment

MAX_SPEC_BYTES = 4 * 1024 * 1024


class ResponseTooLarge(ValueError):
    pass


class RejectedRequest(Exception):
    def __init__(self, status: int) -> None:
        self.status = status
        super().__init__(f"platform returned HTTP {status}")


class PlatformClient:
    def __init__(self, settings: Settings) -> None:
        self.settings = settings
        self.instance = str(uuid4())
        base = urlsplit(settings.platform_url)
        if not base.hostname or settings.platform_token is None:
            raise ValueError("missing platform connection")
        self._connection = http.client.HTTPSConnection(base.hostname, base.port, timeout=12)
        self._path = base.path.rstrip("/") + "/internal/algo/v1"
        self._headers = {
            "Authorization": "Bearer " + settings.platform_token.get_secret_value(),
            "X-Node-Id": settings.node_id,
            "X-Agent-Instance": self.instance,
            "Content-Type": "application/json",
        }
        self._lock = Lock()
        self._closed = False

    def close(self) -> None:
        with self._lock:
            self._closed = True
            self._connection.close()

    def request(self, path: str, body: object | None = None) -> bytes:
        payload = None if body is None else json.dumps(body).encode()
        with self._lock:
            if self._closed:
                raise OSError("platform client stopped")
            try:
                self._connection.request(
                    "GET" if payload is None else "POST", self._path + path, payload, self._headers
                )
                with self._connection.getresponse() as response:
                    if response.status != 200:
                        raise RejectedRequest(response.status)
                    data = response.read(MAX_SPEC_BYTES + 1)
                    if len(data) > MAX_SPEC_BYTES:
                        raise ResponseTooLarge("node response exceeds size limit")
                    # read(n) can return a truncated body without raising IncompleteRead.
                    if response.length:
                        raise http.client.IncompleteRead(b"", response.length)
                    return data
            except (OSError, http.client.HTTPException, RejectedRequest, ValueError):
                # The next sync reconnects. Its coordinator decides whether to replay a receipt.
                self._connection.close()
                raise

    def register(self) -> None:
        self.request(
            "/nodes/register",
            {
                "name": self.settings.node_name or self.settings.node_id,
                "instanceId": self.instance,
                "scenarios": self.settings.scenarios,
                "taskSpecVersions": ["2.1"],
            },
        )

    def report(self, item: Assignment, state: str, reason: str | None = None) -> None:
        self.request(
            item.address + "/receipts",
            {
                "state": state,
                "assignmentEpoch": item.assignmentEpoch,
                "sha256": item.sha256,
                "reasonCode": reason,
                "runId": None,
            },
        )
