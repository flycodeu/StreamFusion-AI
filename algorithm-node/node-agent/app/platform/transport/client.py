import http.client
import json
import re
import ssl
from collections.abc import Mapping
from contextlib import closing
from datetime import UTC, datetime
from email.utils import parsedate_to_datetime
from math import ceil
from threading import Lock
from time import monotonic
from typing import Any
from urllib.parse import urlsplit
from uuid import uuid4

from app.config.settings import Settings
from app.diagnostics.logging import TRACE_PATTERN, trace_id
from app.platform.reporting.origin import confirm_run, pin_run
from app.platform.task_sync.models import Assignment

MAX_SPEC_BYTES = 4 * 1024 * 1024
_ERROR_CODE_RE = re.compile(r"^[A-Za-z0-9_.-]{1,64}$")


class ResponseTooLarge(ValueError):
    pass


class RejectedRequest(Exception):
    def __init__(
        self, status: int, path: str = "", code: str | None = None, retry_after: int = 0
    ) -> None:
        self.status = status
        self.path = path
        self.code = code
        self.retry_after = retry_after
        detail = f"platform returned HTTP {status}"
        if path:
            detail += f" on {path}"
        if code:
            detail += f" ({code})"
        super().__init__(detail)


def _retry_seconds(value: str | None) -> int:
    if not isinstance(value, str) or not value:
        return 0
    if value.isascii() and value.isdigit() and len(value) <= 8:
        return min(72 * 3600, int(value))
    try:
        date = parsedate_to_datetime(value)
        return max(0, min(72 * 3600, ceil((date - datetime.now(UTC)).total_seconds())))
    except (TypeError, ValueError, OverflowError):
        return 0


def _extract_error_code(response: http.client.HTTPResponse) -> str | None:
    try:
        raw = response.read(4096)
    except (OSError, http.client.HTTPException):
        return None
    if not raw:
        return None
    try:
        parsed = json.loads(raw)
    except ValueError:
        return None
    code = parsed.get("code") if isinstance(parsed, dict) else None
    if isinstance(code, str) and _ERROR_CODE_RE.fullmatch(code):
        return code
    return None


class PlatformClient:
    def __init__(
        self, settings: Settings, *, instance: str | None = None, timeout: float = 12
    ) -> None:
        self.settings = settings
        self.instance = instance or str(uuid4())
        base = urlsplit(settings.platform_url)
        if not base.hostname or settings.platform_token is None:
            raise ValueError("missing platform connection")
        self._scheme = base.scheme
        self._host = base.hostname
        self._port = base.port
        self._cafile = settings.platform_ca
        self._connection: http.client.HTTPConnection = self._make_connection(timeout=timeout)
        self._watch_connection: http.client.HTTPConnection = self._make_connection(timeout=14)
        self._health_connection = self._make_connection(timeout=2.0)
        self._health_lock = Lock()
        self._path = base.path.rstrip("/") + "/internal/algo/v1"
        self._headers = {
            "Authorization": "Bearer " + settings.platform_token.get_secret_value(),
            "X-Node-Id": settings.node_id,
            "X-Agent-Instance": self.instance,
            "Content-Type": "application/json",
        }
        self._lock = Lock()
        self._watch_lock = Lock()
        self._result_lock = Lock()
        self._result_connection = self._make_connection(timeout=timeout)
        self._evidence_connection = self._make_connection(timeout=max(20, timeout))
        self._evidence_lock = Lock()
        self._video_connection = self._make_connection(timeout=max(20, timeout))
        self._video_lock = Lock()
        self.result_protocol = 1
        self.result_evidence_recovery = False
        self._result_resume_at = 0.0
        self._closed = False

    def _make_connection(self, *, timeout: float) -> http.client.HTTPConnection:
        if self._scheme == "https":
            if self._cafile:
                context = ssl.create_default_context(cafile=self._cafile)
                return http.client.HTTPSConnection(
                    self._host, self._port, timeout=timeout, context=context
                )
            return http.client.HTTPSConnection(self._host, self._port, timeout=timeout)
        return http.client.HTTPConnection(self._host, self._port, timeout=timeout)

    def close(self) -> None:
        self._closed = True
        try:
            with self._lock:
                self._connection.close()
        finally:
            with self._watch_lock:
                self._watch_connection.close()
            with self._health_lock:
                self._health_connection.close()
            with self._result_lock:
                self._result_connection.close()
            with self._evidence_lock:
                self._evidence_connection.close()
            with self._video_lock:
                self._video_connection.close()

    def _send(
        self,
        connection: http.client.HTTPConnection,
        lock: Lock,
        path: str,
        body: object | None = None,
        *,
        version: int = 1,
    ) -> bytes:
        payload = None if body is None else json.dumps(body).encode()
        headers = dict(self._headers)
        current_trace = trace_id.get()
        if TRACE_PATTERN.fullmatch(current_trace):
            headers["X-Trace-Id"] = current_trace
        with lock:
            if self._closed:
                raise OSError("platform client stopped")
            try:
                connection.request(
                    "GET" if payload is None else "POST",
                    (self._path if version == 1 else self._path.removesuffix("/v1") + "/v2") + path,
                    payload,
                    headers,
                )
                with connection.getresponse() as response:
                    if response.status != 200:
                        delay = _retry_seconds(response.getheader("Retry-After"))
                        if path == "/events/batch" and response.status in (401, 403, 429):
                            delay = max(delay, 1 if response.status == 429 else 30)
                            self._result_resume_at = max(
                                self._result_resume_at, monotonic() + delay
                            )
                        raise RejectedRequest(
                            response.status, path, _extract_error_code(response), delay
                        )
                    data = response.read(MAX_SPEC_BYTES + 1)
                    if len(data) > MAX_SPEC_BYTES:
                        raise ResponseTooLarge("node response exceeds size limit")
                    # read(n) can return a truncated body without raising IncompleteRead.
                    if response.length:
                        raise http.client.IncompleteRead(b"", response.length)
                    return data
            except (OSError, http.client.HTTPException, RejectedRequest, ValueError):
                # The next sync reconnects. Its coordinator decides whether to replay a receipt.
                connection.close()
                raise

    def request(self, path: str, body: object | None = None) -> bytes:
        return self._send(self._connection, self._lock, path, body)

    def authorize_video(self, item: dict[str, Any]) -> bytes:
        return self._send(
            self._video_connection, self._video_lock, "/events/video/authorize", item, version=2
        )

    def result_video(self, item: dict[str, Any]) -> bytes:
        return self._send(
            self._video_connection, self._video_lock, "/events/video", item, version=2
        )

    def source_health(self, items: list[dict[str, Any]]) -> set[str]:
        # This is independent of the long poll, lease renewal and evidence upload.
        raw = self._send(
            self._health_connection, self._health_lock, "/nodes/source-health", {"items": items}
        )
        response = json.loads(raw)
        accepted = response.get("data") if isinstance(response, dict) else None
        if not isinstance(accepted, list) or any(not isinstance(r, str) for r in accepted):
            raise ValueError("invalid source health acknowledgement")
        return set(accepted)

    def result_batch(self, items: list[dict[str, Any]]) -> bytes:
        wait = ceil(self._result_resume_at - monotonic())
        if wait > 0:
            raise RejectedRequest(429, "/events/batch", retry_after=wait)
        evidence = items[0]["revision"] > 1
        return self._send(
            self._evidence_connection if evidence else self._result_connection,
            self._evidence_lock if evidence else self._result_lock,
            "/events/batch",
            {"schemaVersion": "2.0", "items": items},
            version=2,
        )

    def confirm_result_run(self, item: Assignment, run_id: str) -> None:
        confirm_run(self.settings, run_id, item)

    def pin_result_run(self, item: Assignment, run_id: str, camera_id: str) -> None:
        pin_run(self.settings, self.instance, self.result_protocol, run_id, item, camera_id)

    def watch(self, since_revision: int, seconds: int = 8) -> bytes:
        bounded = max(1, min(int(seconds), 10))
        return self._send(
            self._watch_connection,
            self._watch_lock,
            f"/nodes/watch?sinceRevision={since_revision}&seconds={bounded}",
            None,
        )

    def register(self, scenarios: Mapping[str, str] | None = None) -> None:
        declared = dict(self.settings.scenarios if scenarios is None else scenarios)
        raw = self.request(
            "/nodes/register",
            {
                "name": self.settings.node_name or self.settings.node_id,
                "instanceId": self.instance,
                "scenarios": declared,
                "taskSpecVersions": ["2.2"],
            },
        )

        envelope = json.loads(raw or b"{}")
        data = envelope.get("data") if isinstance(envelope, dict) else None
        versions = data.get("resultProtocolVersions") if isinstance(data, dict) else None
        self.result_protocol = 2 if isinstance(versions, list) and "2.0" in versions else 1
        self.result_evidence_recovery = (
            self.result_protocol == 2
            and isinstance(data, dict)
            and data.get("resultEvidenceRecovery") is True
        )

    def offline(self) -> None:
        headers = {**self._headers, "Connection": "close"}
        current_trace = trace_id.get()
        if TRACE_PATTERN.fullmatch(current_trace):
            headers["X-Trace-Id"] = current_trace
        with closing(self._make_connection(timeout=2.0)) as conn:
            conn.request("POST", self._path + "/nodes/offline", b"{}", headers)
            with conn.getresponse() as response:
                response.read(256)
                if response.status not in (200, 404):
                    raise RejectedRequest(response.status, "/nodes/offline")

    def report(
        self,
        item: Assignment,
        state: str,
        reason: str | None = None,
        *,
        run_id: str | None = None,
        observed_at: str | None = None,
    ) -> dict[str, Any]:
        payload: dict[str, Any] = {
            "state": state,
            "assignmentEpoch": item.assignmentEpoch,
            "sha256": item.sha256,
            "reasonCode": reason,
            "runId": run_id,
        }
        if observed_at is not None:
            payload["observedAt"] = observed_at
        raw = self.request(item.address + "/receipts", payload)

        if not raw:
            return {}
        try:
            parsed = json.loads(raw)
        except ValueError:
            return {}
        if isinstance(parsed, dict) and isinstance(parsed.get("data"), dict):
            return dict(parsed["data"])
        return parsed if isinstance(parsed, dict) else {}

    def fetch_windows(self, item: Assignment) -> tuple[str | None, list[dict[str, str]]]:
        raw = self.request(item.address + "/windows")
        parsed = json.loads(raw)
        data = parsed.get("data") if isinstance(parsed, dict) else None
        if not isinstance(data, dict):
            return None, []
        valid_until = data.get("validUntil") if isinstance(data.get("validUntil"), str) else None
        windows = data.get("windows")
        if not isinstance(windows, list):
            return valid_until, []
        result: list[dict[str, str]] = []
        for entry in windows:
            if (
                isinstance(entry, dict)
                and isinstance(entry.get("start"), str)
                and isinstance(entry.get("end"), str)
            ):
                result.append({"start": entry["start"], "end": entry["end"]})
        return valid_until, result

    def fetch_stream(self, item: Assignment) -> str:
        # Ephemeral stream URL must stay in memory only and never be logged or written to SQLite.
        raw = self.request(item.address + "/stream", {})
        parsed = json.loads(raw)
        data = parsed.get("data") if isinstance(parsed, dict) else None
        url = data.get("url") if isinstance(data, dict) else None
        if not isinstance(url, str) or not url.strip():
            raise ValueError("platform returned empty stream url")
        return url
