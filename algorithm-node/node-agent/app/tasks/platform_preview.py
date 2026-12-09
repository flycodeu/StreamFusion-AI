"""Machine-only access to one revocable, annotated WHEP viewer per platform lease."""

from __future__ import annotations

import hmac
import logging
import re
import secrets
import threading
import time
from dataclasses import dataclass

from django.conf import settings
from django.http import HttpRequest, HttpResponseBase
from django.views.decorators.csrf import csrf_exempt
from django.views.decorators.http import require_http_methods

from app.console.api import json_response, parse_json_model
from app.core.errors import ForbiddenError, NodeApiError
from app.supervision.runtime_client import RuntimeClient, RuntimeUnavailable
from app.tasks.preview_views import _map_runtime_error, _WebrtcBody
from app.tasks.zlm_bridge import (
    LocalMediaRuntime,
    MediaBridgeError,
    close_platform_viewer,
    open_platform_viewer,
    resolve_local_media_runtime,
    wait_stream_online,
)

LOG = logging.getLogger(__name__)
TTL = 25
MAX_VIEWERS = 32


@dataclass
class Viewer:
    run: str
    runtime: RuntimeClient
    media: LocalMediaRuntime
    playback_key: str
    app: str = ""
    stream_id: str = ""
    mode: str = ""
    negotiating: bool = False
    resource: str | None = None
    deadline: float = 0.0
    timer: threading.Timer | None = None


_lock = threading.Lock()
_viewers: dict[str, Viewer] = {}


def _release(viewer: Viewer) -> None:
    if viewer.resource:
        try:
            close_platform_viewer(viewer.media, viewer.resource)
        except MediaBridgeError as exc:
            LOG.warning("platform preview media close failed run=%s code=%s", viewer.run, exc.code)
    try:
        viewer.runtime.release_preview_lease(viewer.run, viewer.playback_key)
    except RuntimeUnavailable:
        LOG.warning("platform preview runtime release failed run=%s", viewer.run)


def _expire(viewer_id: str, viewer: Viewer) -> None:
    with _lock:
        if _viewers.get(viewer_id) is not viewer or viewer.deadline > time.monotonic():
            return
        del _viewers[viewer_id]
    _release(viewer)


def _discard(viewer_id: str, viewer: Viewer) -> None:
    with _lock:
        if _viewers.get(viewer_id) is viewer:
            del _viewers[viewer_id]
        if viewer.timer:
            viewer.timer.cancel()
    _release(viewer)


def _renew(viewer: Viewer, *, prepare: bool = False) -> None:
    lease = viewer.runtime.acquire_preview_lease(
        viewer.run,
        viewer_id=viewer.playback_key,
        ttl_seconds=TTL + 5,
        push_base_url=viewer.media.push_base_url if prepare else None,
        ffmpeg_bin=viewer.media.ffmpeg_bin if prepare else None,
    )
    app, stream, mode = (lease.get(key) for key in ("app", "streamId", "mode"))
    publish_base = lease.get("publishBaseUrl")
    configured_zlm = viewer.media.push_base_url.rsplit("/", 1)[0]
    if (
        not isinstance(app, str)
        or not re.fullmatch(r"[A-Za-z0-9._-]{1,64}", app)
        or not isinstance(stream, str)
        or not re.fullmatch(r"[A-Za-z0-9._-]{1,128}", stream)
        or mode not in ("ON_DEMAND", "ALWAYS")
        or not isinstance(publish_base, str)
        or publish_base.rstrip("/").rsplit("/", 1)[0] != configured_zlm
    ):
        raise MediaBridgeError(
            "PREVIEW_STREAM_NOT_READY", "本次运行的预览输出尚不可用，请检查节点推流地址"
        )
    if prepare:
        viewer.app, viewer.stream_id, viewer.mode = app, stream, mode
    elif (app, stream, mode) != (viewer.app, viewer.stream_id, viewer.mode):
        raise NodeApiError("PREVIEW_ENDED", "检测画面地址已变化，请重新打开预览", status=409)


def _arm(viewer_id: str, viewer: Viewer) -> None:
    with _lock:
        if _viewers.get(viewer_id) is not viewer:
            raise NodeApiError("PREVIEW_ENDED", "观看会话已关闭", status=409)
        if viewer.timer:
            viewer.timer.cancel()
        viewer.deadline = time.monotonic() + TTL
        viewer.timer = threading.Timer(TTL, _expire, args=(viewer_id, viewer))
        viewer.timer.daemon = True
        viewer.timer.start()


def _require_platform(request: HttpRequest) -> None:
    secret = settings.NODE.platform_preview_token
    authorization = request.headers.get("Authorization", "")
    if (
        secret is None
        or len(secret.get_secret_value()) < 32
        or not hmac.compare_digest(
            authorization.encode(), ("Bearer " + secret.get_secret_value()).encode()
        )
    ):
        raise ForbiddenError("平台预览凭据无效")


@csrf_exempt
@require_http_methods(["POST", "PUT", "DELETE"])
def platform_preview_api(request: HttpRequest, run_id: str, viewer_id: str) -> HttpResponseBase:
    _require_platform(request)
    run = run_id
    if request.method != "POST":
        with _lock:
            viewer = _viewers.get(viewer_id)
            if viewer is None or viewer.run != run:
                if request.method == "DELETE":
                    return json_response({})
                raise NodeApiError("PREVIEW_ENDED", "观看会话已结束", status=409)
            if request.method == "DELETE":
                del _viewers[viewer_id]
                if viewer.timer:
                    viewer.timer.cancel()
        if request.method == "DELETE":
            _release(viewer)
            return json_response({})
        if not viewer.resource or viewer.deadline <= time.monotonic():
            raise NodeApiError("PREVIEW_ENDED", "观看会话尚未建立", status=409)
        try:
            _renew(viewer)
            _arm(viewer_id, viewer)
        except RuntimeUnavailable as exc:
            raise _map_runtime_error(exc) from None
        except NodeApiError:
            _discard(viewer_id, viewer)
            raise
        return json_response({})

    cfg = settings.NODE
    viewer = Viewer(
        run, RuntimeClient(cfg), resolve_local_media_runtime(cfg), secrets.token_hex(16)
    )
    with _lock:
        if viewer_id in _viewers:
            raise NodeApiError("PREVIEW_CONFLICT", "观看会话已建立", status=409)
        if len(_viewers) >= MAX_VIEWERS:
            raise NodeApiError("PREVIEW_CAPACITY", "节点预览已达到并发上限", status=429)
        _viewers[viewer_id] = viewer
    try:
        _renew(viewer, prepare=True)
        _arm(viewer_id, viewer)
    except Exception as exc:
        _discard(viewer_id, viewer)
        if isinstance(exc, RuntimeUnavailable):
            raise _map_runtime_error(exc) from None
        raise
    playback_url = f"/internal/platform/v1/previews/{viewer_id}/{viewer.playback_key}/whep/"
    return json_response({"mode": viewer.mode, "playbackUrl": playback_url})


@csrf_exempt
@require_http_methods(["POST"])
def platform_preview_whep_api(
    request: HttpRequest, viewer_id: str, playback_key: str
) -> HttpResponseBase:
    _require_platform(request)
    offer = parse_json_model(request, _WebrtcBody, max_bytes=150_000)
    if offer.kind != "annotated":
        raise ForbiddenError("平台任务预览仅提供标注画面")
    with _lock:
        viewer = _viewers.get(viewer_id)
        if (
            viewer is None
            or viewer.playback_key != playback_key
            or viewer.deadline <= time.monotonic()
            or viewer.negotiating
        ):
            raise NodeApiError("PREVIEW_ENDED", "观看地址已过期或已使用", status=409)
        viewer.negotiating = True
    try:
        if not wait_stream_online(viewer.media, viewer.app, viewer.stream_id, timeout=5):
            raise MediaBridgeError("PREVIEW_STREAM_NOT_READY", "检测画面尚未就绪，请稍后重试")
        answer, viewer.resource = open_platform_viewer(
            viewer.media, viewer.app, viewer.stream_id, offer.sdp
        )
        _arm(viewer_id, viewer)
    except Exception:
        _discard(viewer_id, viewer)
        raise
    return json_response({"type": "answer", "sdp": answer})
