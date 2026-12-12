"""Single-frame media source probe for RTSP streams and local video files."""

from __future__ import annotations

import base64
import io
from contextlib import ExitStack
from pathlib import Path
from urllib.parse import unquote, urlsplit

from PIL import Image

from app.diagnostics.logging import redact
from app.sources import HttpMediaError
from app.sources.media import is_file_source, open_media
from app.worker.protocol import ProbeSourceResponse

ALLOWED_STREAM_SCHEMES = frozenset({"rtsp", "rtsps", "rtmp", "http", "https"})
MAX_PREVIEW_WIDTH = 1280


def _normalize_file_path(raw: str) -> Path:
    parsed = urlsplit(raw)
    if parsed.scheme == "file":
        path_text = unquote(parsed.path or "")
        if len(path_text) >= 3 and path_text[0] == "/" and path_text[2] == ":":
            path_text = path_text[1:]
        return Path(path_text)
    return Path(raw)


def probe_source(source_url: str, timeout_sec: float = 5.0) -> ProbeSourceResponse:
    """Validate source, capture one reference frame via PyAV, and return JPEG data URL."""
    cleaned = source_url.strip()
    if not cleaned or any(ch in cleaned for ch in ("\r", "\n", "\x00")):
        raise ValueError("视频源地址包含非法控制字符或为空")

    is_file = is_file_source(cleaned)
    target: str = cleaned
    if is_file:
        path = _normalize_file_path(cleaned)
        if not path.is_file():
            raise ValueError("本地视频文件不存在")
        target = str(path)
    else:
        scheme = urlsplit(cleaned).scheme.lower()
        if scheme not in ALLOWED_STREAM_SCHEMES:
            raise ValueError("仅支持 RTSP/RTMP/HTTP 流地址或本地视频文件")

    resources = ExitStack()
    try:
        container = open_media(resources, target, timeout_sec, timeout_sec)
        video_streams = container.streams.video
        if not video_streams:
            raise RuntimeError("视频源中未找到视频轨")
        stream = video_streams[0]
        codec = str(getattr(stream.codec_context, "name", "") or "unknown")
        fps: float | None = None
        if stream.average_rate:
            try:
                fps_val = float(stream.average_rate)
                if fps_val > 0:
                    fps = round(fps_val, 2)
            except (TypeError, ValueError, ZeroDivisionError):
                fps = None

        first_frame = None
        for frame in container.decode(video=0):
            first_frame = frame
            break
        if first_frame is None:
            raise RuntimeError("未能从视频源解码出首帧")

        orig_w = int(first_frame.width)
        orig_h = int(first_frame.height)
        rgb = first_frame.to_ndarray(format="rgb24")
        img = Image.fromarray(rgb)
        if orig_w > MAX_PREVIEW_WIDTH and orig_h > 0:
            scaled_h = max(1, round(orig_h * (MAX_PREVIEW_WIDTH / orig_w)))
            img = img.resize((MAX_PREVIEW_WIDTH, scaled_h), Image.Resampling.BILINEAR)
        buf = io.BytesIO()
        img.save(buf, format="JPEG", quality=80)
        encoded = base64.b64encode(buf.getvalue()).decode("ascii")
        return ProbeSourceResponse(
            width=orig_w,
            height=orig_h,
            codec=codec,
            fps=fps,
            isFile=is_file,
            imageDataUrl=f"data:image/jpeg;base64,{encoded}",
        )
    except (ValueError, RuntimeError, HttpMediaError):
        raise
    except Exception as exc:
        raise RuntimeError(f"视频源探测失败（{redact(type(exc).__name__)}）") from None
    finally:
        resources.close()
