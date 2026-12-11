"""Local ZLMediaKit & FFmpeg discovery, stream readiness probe, and WebRTC signaling bridge."""

from __future__ import annotations

import configparser
import http.client
import json
import os
import re
import shutil
import time
from contextlib import closing
from dataclasses import dataclass
from pathlib import Path
from urllib.parse import parse_qs, urlencode, urlsplit

from app.config.profile import PROJECT_DIR
from app.config.settings import Settings
from app.core.errors import NodeApiError
from app.environment.discovery.zlm_paths import candidates as zlm_config_candidates

APP_NAME = "algo-preview"
_MAX_ZLM_BYTES = 256 * 1024


class MediaBridgeError(NodeApiError, RuntimeError):
    def __init__(self, code: str, message: str, *, status: int = 503) -> None:
        super().__init__(code, message, status=status)


def preview_coordinates(lease: dict[str, object], *, raw: bool = False) -> tuple[str, str]:
    app = lease.get("app")
    stream = lease.get("rawStreamId" if raw else "streamId")
    if (
        not isinstance(app, str)
        or not re.fullmatch(r"[A-Za-z0-9._-]{1,64}", app)
        or not isinstance(stream, str)
        or not re.fullmatch(r"[A-Za-z0-9._-]{1,128}", stream)
    ):
        raise MediaBridgeError("PREVIEW_STREAM_NOT_READY", "本次运行的预览输出尚不可用")
    return app, stream


@dataclass(frozen=True)
class LocalMediaRuntime:
    zlm_host: str
    http_port: int
    https: bool
    rtsp_port: int
    secret: str
    ffmpeg_bin: str

    @property
    def push_base_url(self) -> str:
        host = (
            f"[{self.zlm_host}]"
            if ":" in self.zlm_host and not self.zlm_host.startswith("[")
            else self.zlm_host
        )
        return f"rtsp://{host}:{self.rtsp_port}/{APP_NAME}"


def resolve_ffmpeg_bin(settings: Settings) -> str:
    if settings.ffmpeg_bin:
        candidate = (PROJECT_DIR.parent / settings.ffmpeg_bin).resolve()
        if candidate.is_file():
            return str(candidate)
        raise MediaBridgeError(
            "FFMPEG_NOT_FOUND",
            f"指定的 FFmpeg 路径不存在：{candidate}",
            status=503,
        )

    suffix = ".exe" if os.name == "nt" else ""
    software = PROJECT_DIR.parent / "software" / "ffmpeg"
    for base in (software / "bin", software):
        bundled = base / f"ffmpeg{suffix}"
        if bundled.is_file():
            return str(bundled.resolve())

    on_path = shutil.which("ffmpeg")
    if on_path:
        return on_path
    raise MediaBridgeError(
        "FFMPEG_NOT_FOUND",
        "未检测到可用的 FFmpeg，请在环境配置检查 FFmpeg 或设置 SF_AGENT_FFMPEG_BIN",
        status=503,
    )


def resolve_local_media_runtime(settings: Settings) -> LocalMediaRuntime:
    ffmpeg_bin = resolve_ffmpeg_bin(settings)
    is_local = settings.zlm_host in {"127.0.0.1", "localhost", "::1"}
    files: list[Path] = (
        [settings.zlm_ini]
        if settings.zlm_ini
        else (zlm_config_candidates(settings.zlm_root) if is_local else [])
    )
    if len(files) > 1:
        raise MediaBridgeError(
            "ZLM_NOT_CONFIGURED",
            "检测到多个 ZLMediaKit config.ini，请配置 SF_AGENT_ZLM_INI",
            status=503,
        )

    ports: dict[str, int] = {}
    ini_secret = ""
    if files:
        parser = configparser.ConfigParser(interpolation=None, strict=False)
        try:
            with files[0].open(encoding="utf-8-sig") as stream:
                parser.read_file(stream)
            for section, option, key in (
                ("http", "port", "http"),
                ("http", "sslport", "https"),
                ("rtsp", "port", "rtsp"),
            ):
                port = parser.getint(section, option, fallback=0)
                if 0 < port <= 65535:
                    ports[key] = port
            if is_local:
                ini_secret = parser.get("api", "secret", fallback="").strip()
        except (OSError, ValueError, configparser.Error) as exc:
            raise MediaBridgeError(
                "ZLM_NOT_CONFIGURED",
                f"读取 ZLMediaKit 配置失败：{exc}",
                status=503,
            ) from None

    http_port = settings.zlm_http_port or ports.get("https" if settings.zlm_https else "http")
    if not http_port:
        raise MediaBridgeError(
            "ZLM_NOT_CONFIGURED",
            "未配置 ZLMediaKit HTTP 端口或 config.ini，无法建立实时预览",
            status=503,
        )

    rtsp_port = settings.zlm_rtsp_port or ports.get("rtsp") or 554
    secret = (
        settings.zlm_secret.get_secret_value() if settings.zlm_secret is not None else ini_secret
    )
    return LocalMediaRuntime(
        zlm_host=settings.zlm_host,
        http_port=int(http_port),
        https=bool(settings.zlm_https),
        rtsp_port=int(rtsp_port),
        secret=secret,
        ffmpeg_bin=ffmpeg_bin,
    )


def _zlm_exchange(
    media: LocalMediaRuntime,
    method: str,
    path: str,
    *,
    body: bytes | None = None,
    content_type: str | None = None,
    timeout: float = 4.0,
    accepted: tuple[int, ...] = (200,),
) -> tuple[bytes, str | None]:
    client_cls = http.client.HTTPSConnection if media.https else http.client.HTTPConnection
    headers: dict[str, str] = {"Accept": "application/json"}
    if content_type:
        headers["Content-Type"] = content_type
    try:
        with closing(client_cls(media.zlm_host, media.http_port, timeout=timeout)) as conn:
            conn.request(method, path, body=body, headers=headers)
            with conn.getresponse() as resp:
                raw = resp.read(_MAX_ZLM_BYTES + 1)
                if len(raw) > _MAX_ZLM_BYTES:
                    raise MediaBridgeError("ZLM_BAD_RESPONSE", "ZLM 响应体积超出上限", status=502)
                if resp.status not in accepted:
                    raise MediaBridgeError(
                        "ZLM_UNAVAILABLE",
                        f"ZLM 服务返回异常状态 HTTP {resp.status}",
                        status=502,
                    )
                location = resp.getheader("Location")
    except MediaBridgeError:
        raise
    except (OSError, http.client.HTTPException) as exc:
        raise MediaBridgeError(
            "ZLM_UNAVAILABLE",
            f"无法连接 ZLMediaKit（{media.zlm_host}:{media.http_port}）：{exc}",
            status=503,
        ) from None

    return raw, location


def _zlm_request(
    media: LocalMediaRuntime,
    method: str,
    path: str,
    *,
    body: bytes | None = None,
    content_type: str | None = None,
    timeout: float = 4.0,
) -> dict[str, object]:
    raw, _ = _zlm_exchange(
        media, method, path, body=body, content_type=content_type, timeout=timeout
    )
    try:
        parsed = json.loads(raw)
    except ValueError:
        raise MediaBridgeError("ZLM_BAD_RESPONSE", "ZLM 返回了无效 JSON", status=502) from None
    if not isinstance(parsed, dict):
        raise MediaBridgeError("ZLM_BAD_RESPONSE", "ZLM 返回格式异常", status=502)
    return parsed


def open_platform_viewer(
    media: LocalMediaRuntime, app_name: str, stream_id: str, sdp: str
) -> tuple[str, str]:
    params = {"app": app_name, "stream": stream_id}
    if media.secret:
        params["secret"] = media.secret
    raw, location = _zlm_exchange(
        media,
        "POST",
        f"/index/api/whep?{urlencode(params)}",
        body=sdp.encode(),
        content_type="application/sdp",
        timeout=6.0,
        accepted=(201,),
    )
    if location and len(location) <= 2048:
        resource = urlsplit(location)
        query = parse_qs(resource.query)
        if resource.path == "/index/api/delete_webrtc" and set(query) == {"id", "token"}:
            return raw.decode("utf-8", errors="replace"), resource.path + "?" + resource.query
    raise MediaBridgeError("ZLM_WHEP_UNAVAILABLE", "预览媒体服务未返回可关闭的观看会话")


def close_platform_viewer(media: LocalMediaRuntime, resource: str) -> None:
    _zlm_exchange(media, "DELETE", resource, timeout=3.0, accepted=(200, 404))


def is_stream_online(
    media: LocalMediaRuntime,
    app_name: str,
    stream_id: str,
    *,
    timeout: float = 2.0,
) -> bool:
    params: dict[str, str] = {
        "schema": "rtsp",
        "vhost": "__defaultVhost__",
        "app": app_name,
        "stream": stream_id,
    }
    if media.secret:
        params["secret"] = media.secret
    data = _zlm_request(
        media,
        "GET",
        f"/index/api/isMediaOnline?{urlencode(params)}",
        timeout=timeout,
    )
    if data.get("code") == -100:
        raise MediaBridgeError(
            "ZLM_AUTH_FAILED",
            "ZLM API 密钥鉴权失败，请核对 SF_AGENT_ZLM_SECRET",
            status=502,
        )
    return bool(data.get("online"))


def wait_stream_online(
    media: LocalMediaRuntime,
    app_name: str,
    stream_id: str,
    *,
    timeout: float = 6.0,
) -> bool:
    deadline = time.monotonic() + max(0.2, timeout)
    while True:
        if is_stream_online(media, app_name, stream_id, timeout=2.0):
            return True
        if time.monotonic() >= deadline:
            return False
        time.sleep(0.2)


def exchange_webrtc_sdp(
    media: LocalMediaRuntime,
    app_name: str,
    stream_id: str,
    offer_sdp: str,
    *,
    timeout: float = 8.0,
) -> dict[str, str]:
    params: dict[str, str] = {
        "app": app_name,
        "stream": stream_id,
        "type": "play",
    }
    if media.secret:
        params["secret"] = media.secret
    res = _zlm_request(
        media,
        "POST",
        f"/index/api/webrtc?{urlencode(params)}",
        body=offer_sdp.encode("utf-8"),
        content_type="application/sdp",
        timeout=timeout,
    )
    if res.get("code") != 0 or not isinstance(res.get("sdp"), str) or not res["sdp"]:
        code = res.get("code")
        msg = res.get("msg")
        detail = f"code={code}" + (f", {msg}" if msg else "")
        raise MediaBridgeError(
            "ZLM_WEBRTC_FAILED",
            f"ZLM WebRTC 协商失败（{detail}）",
            status=502,
        )
    return {"type": "answer", "sdp": str(res["sdp"])}
