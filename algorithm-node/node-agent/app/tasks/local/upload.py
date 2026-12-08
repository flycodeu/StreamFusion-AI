"""Managed local video upload storage and bounded HTTP Range streaming."""

from __future__ import annotations

import logging
import os
import re
import time
from collections.abc import Iterator
from pathlib import Path
from uuid import uuid4

from django.core.files.uploadedfile import UploadedFile
from django.db import DatabaseError
from django.http import HttpRequest, HttpResponse, HttpResponseBase, StreamingHttpResponse

from app.config.settings import Settings
from app.tasks.db import db_session
from app.tasks.local.crypto import decrypt_source
from app.tasks.local.models import LocalTask

LOG = logging.getLogger("streamfusion.local_tasks.upload")

ALLOWED_VIDEO_EXTENSIONS = frozenset({".mp4", ".mkv", ".avi", ".mov", ".flv", ".ts", ".webm"})
MAX_UPLOAD_VIDEO_BYTES = 512 * 1024 * 1024

VIDEO_MIME_TYPES: dict[str, str] = {
    ".mp4": "video/mp4",
    ".webm": "video/webm",
    ".mov": "video/quicktime",
    ".mkv": "video/x-matroska",
    ".avi": "video/x-msvideo",
    ".flv": "video/x-flv",
    ".ts": "video/mp2t",
}

_TOKEN_RE = re.compile(r"^[0-9a-f]{32}\.(?:mp4|mkv|avi|mov|flv|ts|webm)$")
_RANGE_RE = re.compile(r"^bytes=(\d*)-(\d*)$")
_CHUNK_BYTES = 64 * 1024


def save_uploaded_video(
    settings: Settings,
    uploaded: UploadedFile,
    *,
    max_bytes: int = MAX_UPLOAD_VIDEO_BYTES,
) -> tuple[Path, str, int]:
    """Stream an uploaded video file into work_dir/uploaded-videos safely."""
    safe_name = Path(uploaded.name or "").name.strip()
    ext = Path(safe_name).suffix.lower()
    if not safe_name or ext not in ALLOWED_VIDEO_EXTENSIONS:
        raise ValueError("仅支持 MP4 / MKV / AVI / MOV / FLV / TS / WEBM 视频文件")

    if uploaded.size is not None and uploaded.size > max_bytes:
        raise ValueError(f"视频文件不能超过 {max_bytes // (1024 * 1024)} MiB")

    upload_dir = (settings.work_dir / "uploaded-videos").resolve()
    upload_dir.mkdir(parents=True, exist_ok=True)
    tmp_path = upload_dir / f".upload-{uuid4().hex}.tmp"
    dest_path = upload_dir / f"{uuid4().hex}{ext}"

    written = 0
    try:
        with tmp_path.open("wb") as handle:
            for chunk in uploaded.chunks():
                written += len(chunk)
                if written > max_bytes:
                    raise ValueError(f"视频文件不能超过 {max_bytes // (1024 * 1024)} MiB")
                handle.write(chunk)
        if written == 0:
            raise ValueError("上传的视频文件为空")
        os.replace(tmp_path, dest_path)
    except Exception:
        tmp_path.unlink(missing_ok=True)
        raise

    return dest_path, safe_name, written


def resolve_uploaded_video(settings: Settings, token: str) -> Path | None:
    """Validate an uploaded-video token and return its safe resolved Path inside uploaded-videos."""
    cleaned = token.strip()
    if not _TOKEN_RE.fullmatch(cleaned):
        return None
    upload_dir = (settings.work_dir / "uploaded-videos").resolve()
    candidate = upload_dir / cleaned
    if candidate.is_symlink():
        return None
    try:
        resolved = candidate.resolve()
    except OSError:
        return None
    if resolved.is_symlink() or not resolved.is_relative_to(upload_dir):
        return None
    return resolved if resolved.is_file() else None


def resolve_local_video_file(raw_path: str) -> Path | None:
    """Validate a configured FILE task path points to an existing regular video file."""
    cleaned = raw_path.strip()
    if not cleaned:
        return None
    candidate = Path(cleaned)
    if candidate.is_symlink() or candidate.suffix.lower() not in ALLOWED_VIDEO_EXTENSIONS:
        return None
    try:
        resolved = candidate.resolve()
    except OSError:
        return None
    if resolved.is_symlink() or resolved.suffix.lower() not in ALLOWED_VIDEO_EXTENSIONS:
        return None
    return resolved if resolved.is_file() else None


def resolve_managed_upload_path(settings: Settings, raw_path: str) -> Path | None:
    """Return resolved Path only if raw_path points to a non-symlink file inside uploaded-videos."""
    cleaned = raw_path.strip()
    if not cleaned:
        return None
    upload_dir = (settings.work_dir / "uploaded-videos").resolve()
    candidate = Path(cleaned)
    if candidate.is_symlink():
        return None
    try:
        resolved = candidate.resolve()
    except OSError:
        return None
    if resolved.is_symlink() or not resolved.is_relative_to(upload_dir):
        return None
    if not _TOKEN_RE.fullmatch(resolved.name):
        return None
    return resolved if resolved.is_file() else None


def referenced_upload_paths(settings: Settings) -> set[Path]:
    """Collect resolved managed uploaded-video paths currently referenced by LocalTask rows."""
    refs: set[Path] = set()
    with db_session():
        encrypted_sources = list(
            LocalTask.objects.filter(source_type="FILE").values_list("source_encrypted", flat=True)
        )
    for token in encrypted_sources:
        if not isinstance(token, str) or not token:
            continue
        try:
            raw_path = decrypt_source(settings, token)
        except ValueError:
            continue
        managed = resolve_managed_upload_path(settings, raw_path)
        if managed is not None:
            refs.add(managed)
    return refs


def delete_uploaded_video_if_unreferenced(settings: Settings, raw_path: str | None) -> bool:
    """Remove a managed uploaded video if no remaining LocalTask references it."""
    if not raw_path:
        return False
    target = resolve_managed_upload_path(settings, raw_path)
    if target is None:
        return False
    if target in referenced_upload_paths(settings):
        return False
    try:
        target.unlink(missing_ok=True)
        return True
    except OSError as exc:
        LOG.warning("Failed to delete unreferenced uploaded video %s: %s", target.name, exc)
        return False


def cleanup_unreferenced_uploaded_videos(
    settings: Settings,
    *,
    min_age_seconds: float = 3600.0,
) -> int:
    """Delete aged uploaded videos inside uploaded-videos that are unreferenced by any task."""
    upload_dir = (settings.work_dir / "uploaded-videos").resolve()
    if not upload_dir.is_dir():
        return 0
    try:
        refs = referenced_upload_paths(settings)
    except DatabaseError:
        return 0
    now = time.time()
    deleted = 0
    for entry in upload_dir.iterdir():
        if entry.is_symlink() or not entry.is_file():
            continue
        if not _TOKEN_RE.fullmatch(entry.name):
            continue
        try:
            resolved = entry.resolve()
        except OSError:
            continue
        if resolved in refs or not resolved.is_relative_to(upload_dir):
            continue
        try:
            age = now - resolved.stat().st_mtime
            if age < min_age_seconds:
                continue
            resolved.unlink(missing_ok=True)
            deleted += 1
        except OSError:
            continue
    return deleted


def _iter_file_range(path: Path, start: int, length: int) -> Iterator[bytes]:
    remaining = length
    with path.open("rb") as handle:
        handle.seek(start)
        while remaining > 0:
            chunk = handle.read(min(_CHUNK_BYTES, remaining))
            if not chunk:
                break
            remaining -= len(chunk)
            yield chunk


def build_range_video_response(request: HttpRequest, file_path: Path) -> HttpResponseBase:
    """Serve a local video file with full HTTP Byte-Range (200 / 206 / 416) support."""
    size = file_path.stat().st_size
    content_type = VIDEO_MIME_TYPES.get(file_path.suffix.lower(), "application/octet-stream")
    range_header = (request.META.get("HTTP_RANGE") or "").strip()

    if not range_header:
        resp = StreamingHttpResponse(
            _iter_file_range(file_path, 0, size),
            status=200,
            content_type=content_type,
        )
        resp["Content-Length"] = str(size)
        resp["Accept-Ranges"] = "bytes"
        resp["Cache-Control"] = "private, no-store"
        resp["X-Content-Type-Options"] = "nosniff"
        return resp

    match = _RANGE_RE.fullmatch(range_header)
    if match is None or size <= 0:
        bad = HttpResponse(status=416)
        bad["Content-Range"] = f"bytes */{size}"
        return bad

    start_raw, end_raw = match.groups()
    if not start_raw and not end_raw:
        bad = HttpResponse(status=416)
        bad["Content-Range"] = f"bytes */{size}"
        return bad

    if start_raw:
        start = int(start_raw)
        end = int(end_raw) if end_raw else size - 1
    else:
        suffix_len = int(end_raw)
        if suffix_len <= 0:
            bad = HttpResponse(status=416)
            bad["Content-Range"] = f"bytes */{size}"
            return bad
        start = max(0, size - suffix_len)
        end = size - 1

    if start >= size or end < start:
        bad = HttpResponse(status=416)
        bad["Content-Range"] = f"bytes */{size}"
        return bad

    end = min(end, size - 1)
    length = end - start + 1
    partial = StreamingHttpResponse(
        _iter_file_range(file_path, start, length),
        status=206,
        content_type=content_type,
    )
    partial["Content-Length"] = str(length)
    partial["Content-Range"] = f"bytes {start}-{end}/{size}"
    partial["Accept-Ranges"] = "bytes"
    partial["Cache-Control"] = "private, no-store"
    partial["X-Content-Type-Options"] = "nosniff"
    return partial
