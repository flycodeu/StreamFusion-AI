"""RBAC-protected Node Agent proxy endpoints for live ZLM WebRTC preview."""

from __future__ import annotations

import re
from typing import Any, Literal

from django.conf import settings
from django.http import HttpRequest, HttpResponseBase
from django.views.decorators.http import require_http_methods, require_POST
from pydantic import BaseModel, ConfigDict, Field, field_validator

from app.console.api import json_response, parse_json_model, require_node_auth
from app.core.enums import ErrorCode
from app.core.errors import (
    BadGatewayError,
    BadRequestError,
    ForbiddenError,
    NodeApiError,
    ServiceUnavailableError,
)
from app.supervision.runtime_client import RuntimeClient, RuntimeRejected, RuntimeUnavailable
from app.tasks.zlm_bridge import (
    exchange_webrtc_sdp,
    preview_coordinates,
    resolve_local_media_runtime,
    wait_stream_online,
)

_VIEWER_ID_RE = re.compile(r"^[A-Za-z0-9._-]{1,64}$")
_MAX_SDP_BYTES = 131072


class _PreviewLeaseBody(BaseModel):
    model_config = ConfigDict(extra="ignore")

    viewerId: str | None = None
    ttlSeconds: float = 30.0

    @field_validator("viewerId", mode="before")
    @classmethod
    def _validate_viewer_id(cls, val: object) -> str | None:
        if val is None:
            return None
        candidate = str(val).strip()
        if not _VIEWER_ID_RE.fullmatch(candidate):
            raise NodeApiError(ErrorCode.INVALID_VIEWER_ID, "viewerId 格式无效", status=400)
        return candidate

    @field_validator("ttlSeconds", mode="before")
    @classmethod
    def _validate_ttl(cls, val: object) -> float:
        try:
            ttl = float(30.0 if val is None else val)  # type: ignore[arg-type]
        except (TypeError, ValueError) as exc:
            raise NodeApiError(ErrorCode.INVALID_TTL, "ttlSeconds 必须为数字", status=400) from exc
        if not (5.0 <= ttl <= 120.0):
            raise NodeApiError(ErrorCode.INVALID_TTL, "ttlSeconds 须在 5 到 120 秒之间", status=400)
        return ttl


class _WebrtcBody(BaseModel):
    model_config = ConfigDict(extra="ignore")

    kind: Literal["annotated", "raw"] = "annotated"
    sdp: str

    @field_validator("kind", mode="before")
    @classmethod
    def _validate_kind(cls, val: object) -> str:
        raw = str(val or "annotated")
        if raw not in {"annotated", "raw"}:
            raise NodeApiError(ErrorCode.INVALID_KIND, "kind 仅支持 annotated 或 raw", status=400)
        return raw

    @field_validator("sdp", mode="before")
    @classmethod
    def _validate_sdp(cls, val: object) -> str:
        if (
            not isinstance(val, str)
            or "v=0" not in val
            or len(val.encode("utf-8")) > _MAX_SDP_BYTES
        ):
            raise NodeApiError(ErrorCode.INVALID_SDP, "WebRTC SDP Offer 无效", status=400)
        return val


class _NodeWebrtcBody(_WebrtcBody):
    viewerId: str = Field(pattern=_VIEWER_ID_RE)


def _map_runtime_error(exc: RuntimeUnavailable) -> NodeApiError:
    if isinstance(exc, RuntimeRejected):
        detail = exc.detail or str(exc)
        if exc.status in {403, 404, 409}:
            fallback_map = {
                403: ErrorCode.PREVIEW_FORBIDDEN,
                404: ErrorCode.RUN_NOT_FOUND,
                409: ErrorCode.PREVIEW_CONFLICT,
            }
            # Preserve Runtime's domain code when distinct (e.g. PREVIEW_VIDEO_COMPLETED),
            # while keeping backwards-compatible fallback for generic HTTP status rejections.
            if exc.code in {
                "PREVIEW_VIDEO_COMPLETED",
                "PREVIEW_RUN_NOT_ACTIVE",
                "PREVIEW_DISABLED",
            }:
                resolved_code = (
                    ErrorCode.PREVIEW_FORBIDDEN if exc.code == "PREVIEW_DISABLED" else exc.code
                )
            else:
                resolved_code = fallback_map[exc.status]
            return NodeApiError(resolved_code, detail, status=exc.status)
        return BadGatewayError(detail)
    return ServiceUnavailableError("Runtime 预览服务不可用")


@require_POST
@require_node_auth
def preview_lease_api(request: HttpRequest, run_id: Any) -> HttpResponseBase:
    payload = parse_json_model(request, _PreviewLeaseBody, allow_empty=True)
    media = resolve_local_media_runtime(settings.NODE)
    rt = RuntimeClient(settings.NODE)
    try:
        lease = rt.acquire_preview_lease(
            str(run_id),
            viewer_id=payload.viewerId,
            ttl_seconds=payload.ttlSeconds,
            push_base_url=media.push_base_url,
            ffmpeg_bin=media.ffmpeg_bin,
        )
    except RuntimeUnavailable as exc:
        raise _map_runtime_error(exc) from None
    lease.pop("publishBaseUrl", None)
    return json_response(lease)


@require_http_methods(["DELETE"])
@require_node_auth
def preview_lease_release_api(
    request: HttpRequest,
    run_id: Any,
    viewer_id: str,
) -> HttpResponseBase:
    if not _VIEWER_ID_RE.fullmatch(viewer_id):
        raise BadRequestError("viewerId 格式无效", code=ErrorCode.INVALID_VIEWER_ID)
    rt = RuntimeClient(settings.NODE)
    try:
        result = rt.release_preview_lease(str(run_id), viewer_id)
    except RuntimeUnavailable as exc:
        raise _map_runtime_error(exc) from None
    return json_response(result)


@require_POST
@require_node_auth
def preview_webrtc_api(request: HttpRequest, run_id: Any) -> HttpResponseBase:
    raw_kind = parse_json_model(request, _NodeWebrtcBody) if request.body else None
    if raw_kind is None:
        raise BadRequestError("请求体不能为空", code=ErrorCode.BAD_JSON)
    if raw_kind.kind == "raw" and not getattr(request.user, "is_superuser", False):
        raise ForbiddenError("仅节点管理员可查看原始流预览")

    media = resolve_local_media_runtime(settings.NODE)
    try:
        lease = RuntimeClient(settings.NODE).acquire_preview_lease(
            str(run_id), viewer_id=raw_kind.viewerId, ttl_seconds=30.0
        )
    except RuntimeUnavailable as exc:
        raise _map_runtime_error(exc) from None
    app, stream_id = preview_coordinates(lease, raw=raw_kind.kind == "raw")
    if not wait_stream_online(media, app, stream_id, timeout=6.0):
        raise ServiceUnavailableError(
            "Worker 推流尚未就绪，请确认 FFmpeg 与 ZLM 正常运行后重试",
            code=ErrorCode.PREVIEW_STREAM_NOT_READY,
        )
    answer = exchange_webrtc_sdp(media, app, stream_id, raw_kind.sdp, timeout=8.0)
    return json_response(answer)
