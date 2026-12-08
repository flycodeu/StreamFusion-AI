"""Preview viewer lease calculation and TTL expiry helpers for worker supervision."""

from __future__ import annotations

import asyncio
from collections.abc import Callable
from datetime import UTC, datetime, timedelta
from typing import Any
from uuid import UUID, uuid4

from app.core.time_utils import utc_now_iso
from app.worker.protocol import PreviewLeaseResponse
from app.worker.spec_models import parse_task_spec


def parse_preview_config(spec: dict[str, Any]) -> tuple[str, bool, float]:
    cfg = parse_task_spec(spec).preview_config()
    return cfg.annotatedMode, cfg.rawEnabled, cfg.outputFps


def register_preview_viewer(
    *,
    run_id: str,
    lease_run_uuid: UUID,
    spec: dict[str, Any],
    viewers: dict[str, asyncio.TimerHandle],
    current_push_base_url: str | None,
    current_ffmpeg_bin: str | None,
    viewer_id: str | None,
    ttl_seconds: float,
    push_base_url: str | None,
    ffmpeg_bin: str | None,
    on_expire: Callable[[str, str], None],
) -> tuple[PreviewLeaseResponse, bool, dict[str, Any], str | None, str | None]:
    ttl = max(5.0, min(120.0, float(ttl_seconds)))
    loop = asyncio.get_running_loop()
    mode, raw_enabled, _fps = parse_preview_config(spec)

    next_push = current_push_base_url
    next_ffmpeg = current_ffmpeg_bin
    target_updated = False
    if isinstance(push_base_url, str) and push_base_url.strip():
        clean_push = push_base_url.strip()
        if current_push_base_url != clean_push:
            next_push = clean_push
            target_updated = True
    if isinstance(ffmpeg_bin, str) and ffmpeg_bin.strip():
        clean_ffmpeg = ffmpeg_bin.strip()
        if current_ffmpeg_bin != clean_ffmpeg:
            next_ffmpeg = clean_ffmpeg
            target_updated = True

    vid = (viewer_id or uuid4().hex[:16]).strip()
    existing_timer = viewers.pop(vid, None)
    if existing_timer is not None:
        existing_timer.cancel()
    was_empty = len(viewers) == 0
    viewers[vid] = loop.call_later(ttl, on_expire, run_id, vid)

    should_send_cmd = (mode == "ON_DEMAND" and was_empty) or target_updated
    cmd_payload: dict[str, Any] = {}
    if should_send_cmd:
        cmd_payload = {
            "type": "preview",
            "enabled": True,
            "pushBaseUrl": next_push,
            "ffmpegBin": next_ffmpeg,
        }

    expires_at = utc_now_iso(datetime.now(UTC) + timedelta(seconds=ttl))
    lease = PreviewLeaseResponse(
        runId=lease_run_uuid,
        viewerId=vid,
        mode=mode,
        rawEnabled=raw_enabled,
        activeViewers=len(viewers),
        expiresAt=expires_at,
        app="algo-preview",
        streamId=run_id,
        rawStreamId=f"{run_id}_raw" if raw_enabled else None,
    )
    return lease, should_send_cmd, cmd_payload, next_push, next_ffmpeg


def unregister_preview_viewer(
    *,
    spec: dict[str, Any],
    viewers: dict[str, asyncio.TimerHandle],
    viewer_id: str,
) -> tuple[int, bool]:
    timer = viewers.pop(viewer_id, None)
    if timer is not None:
        timer.cancel()
    remaining = len(viewers)
    mode, _raw_enabled, _fps = parse_preview_config(spec)
    return remaining, (mode == "ON_DEMAND" and remaining == 0)
