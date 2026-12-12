"""Bounded, authenticated local HTTP client from node-agent to algorithm-runtime."""

from __future__ import annotations

import http.client
import json
import urllib.parse
from contextlib import closing
from typing import Any

from app.config.settings import Settings
from app.diagnostics.logging import TRACE_PATTERN, trace_id

MAX_RESPONSE_BYTES = 4 * 1024 * 1024
CONTROL_STOP_TIMEOUT_SECONDS = 15.0


class RuntimeUnavailable(Exception):
    pass


class RuntimeRejected(RuntimeUnavailable):
    def __init__(self, status: int, detail: str = "", *, code: str | None = None) -> None:
        self.status = status
        self.detail = detail
        self.code = code
        super().__init__(f"runtime returned HTTP {status}" + (f": {detail}" if detail else ""))


class RuntimeClient:
    def __init__(self, settings: Settings, *, timeout: float = 5.0) -> None:
        self._port = settings.runtime_port
        self._token = (
            settings.runtime_token.get_secret_value()
            if settings.runtime_token is not None
            else None
        )
        self._timeout = timeout

    def _headers(self, *, has_body: bool) -> dict[str, str]:
        headers = {"Accept": "application/json"}
        if has_body:
            headers["Content-Type"] = "application/json"
        if self._token:
            headers["X-Runtime-Token"] = self._token
        current_trace = trace_id.get()
        if TRACE_PATTERN.fullmatch(current_trace):
            headers["X-Trace-Id"] = current_trace
        return headers

    def _request(
        self,
        method: str,
        path: str,
        body: object | None = None,
        *,
        expected: tuple[int, ...] = (200,),
        timeout: float | None = None,
    ) -> dict[str, Any]:
        payload = None if body is None else json.dumps(body, ensure_ascii=False).encode("utf-8")
        req_timeout = self._timeout if timeout is None else timeout
        try:
            with closing(
                http.client.HTTPConnection("127.0.0.1", self._port, timeout=req_timeout)
            ) as conn:
                conn.request(method, path, payload, self._headers(has_body=payload is not None))
                with conn.getresponse() as response:
                    data = response.read(MAX_RESPONSE_BYTES + 1)
                    if len(data) > MAX_RESPONSE_BYTES:
                        raise RuntimeUnavailable("runtime response exceeded size limit")
                    if response.status not in expected:
                        detail = ""
                        err_code: str | None = None
                        try:
                            err_body = json.loads(data)
                            if isinstance(err_body, dict):
                                raw_code = err_body.get("code")
                                if isinstance(raw_code, str) and raw_code:
                                    err_code = raw_code
                                raw_msg = err_body.get("message") or err_body.get("detail")
                                if raw_msg:
                                    detail = str(raw_msg)
                        except ValueError:
                            pass
                        raise RuntimeRejected(response.status, detail, code=err_code)
        except RuntimeRejected:
            raise
        except (OSError, http.client.HTTPException) as exc:
            raise RuntimeUnavailable(str(exc)) from exc

        try:
            parsed = json.loads(data)
        except ValueError as exc:
            raise RuntimeUnavailable("invalid JSON from runtime") from exc
        if not isinstance(parsed, dict):
            raise RuntimeUnavailable("unexpected non-object response from runtime")
        return parsed

    def capabilities(self) -> dict[str, Any]:
        return self._request("GET", "/capabilities", expected=(200,))

    def inference_snapshot(self) -> dict[str, Any]:
        return self._request("GET", "/internal/runtime/v1/inference", timeout=2.0)

    def apply_inference_policy(self, policy: dict[str, Any]) -> dict[str, Any]:
        return self._request("POST", "/internal/runtime/v1/inference/policy", policy, timeout=2.0)

    def list_runs(self) -> list[dict[str, Any]]:
        data = self._request("GET", "/internal/runtime/v1/runs", expected=(200,))
        items = data.get("items")
        if not isinstance(items, list):
            return []
        return [item for item in items if isinstance(item, dict)]

    def start_run(self, payload: dict[str, Any]) -> dict[str, Any]:
        return self._request("POST", "/internal/runtime/v1/runs", payload, expected=(200, 201))

    def renew_lease(self, run_id: str, deadline: str) -> None:
        self._request(
            "PUT", f"/internal/runtime/v1/runs/{run_id}/lease", {"leaseExpiresAt": deadline}
        )

    def update_windows(self, run_id: str, windows: list[dict[str, str]]) -> dict[str, Any] | None:
        try:
            return self._request(
                "POST",
                f"/internal/runtime/v1/runs/{run_id}/windows",
                {"windows": windows},
                expected=(200,),
            )
        except RuntimeRejected as exc:
            if exc.status == 404:
                return None
            raise

    def stop_run(self, run_id: str, *, handover: bool = False) -> dict[str, Any] | None:
        suffix = "?handover=true" if handover else ""
        try:
            return self._request(
                "DELETE",
                f"/internal/runtime/v1/runs/{run_id}{suffix}",
                expected=(200,),
                timeout=CONTROL_STOP_TIMEOUT_SECONDS,
            )
        except RuntimeRejected as exc:
            if exc.status == 404:
                return None
            raise

    def fence(self, agent_instance_id: str, scope: str = "ALL") -> int:
        data = self._request(
            "POST",
            "/internal/runtime/v1/fence",
            {"agentInstanceId": agent_instance_id, "scope": scope},
            expected=(200,),
            timeout=CONTROL_STOP_TIMEOUT_SECONDS,
        )
        fenced = data.get("fenced", 0)
        return int(fenced) if isinstance(fenced, int) and not isinstance(fenced, bool) else 0

    def probe_source(self, source_url: str, timeout_seconds: float = 5.0) -> dict[str, Any]:
        return self._request(
            "POST",
            "/internal/runtime/v1/sources/probe",
            {"sourceUrl": source_url, "timeoutSeconds": timeout_seconds},
            expected=(200,),
            timeout=timeout_seconds + 5.0,
        )

    def acquire_preview_lease(
        self,
        run_id: str,
        *,
        viewer_id: str | None = None,
        ttl_seconds: float = 30.0,
        push_base_url: str | None = None,
        ffmpeg_bin: str | None = None,
    ) -> dict[str, Any]:
        body: dict[str, Any] = {"ttlSeconds": float(ttl_seconds)}
        if viewer_id:
            body["viewerId"] = viewer_id
        if push_base_url:
            body["pushBaseUrl"] = push_base_url
        if ffmpeg_bin:
            body["ffmpegBin"] = ffmpeg_bin
        return self._request(
            "POST",
            f"/internal/runtime/v1/runs/{run_id}/preview/lease",
            body,
            expected=(200,),
        )

    def release_preview_lease(self, run_id: str, viewer_id: str) -> dict[str, Any]:
        safe_viewer = urllib.parse.quote(viewer_id, safe="")
        return self._request(
            "DELETE",
            f"/internal/runtime/v1/runs/{run_id}/preview/lease/{safe_viewer}",
            expected=(200,),
        )

    def list_pending_events(self, *, limit: int = 100) -> list[dict[str, Any]]:
        bounded = max(1, min(512, int(limit)))
        data = self._request(
            "GET",
            f"/internal/runtime/v1/events/pending?limit={bounded}&includeIntents=true",
            expected=(200,),
        )
        items = data.get("items")
        if not isinstance(items, list):
            return []
        return [item for item in items if isinstance(item, dict)]

    def ack_event(self, event_id: str) -> bool:
        data = self._request("POST", f"/internal/runtime/v1/events/{event_id}/ack", expected=(200,))
        return bool(data.get("acked", False))
