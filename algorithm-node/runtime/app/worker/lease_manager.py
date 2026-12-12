"""Run lease expiration and preview viewer lease lifecycle helpers."""

from __future__ import annotations

import asyncio
import logging
from collections.abc import Callable
from datetime import UTC, datetime
from typing import Any

from app.core.enums import (
    ACTIVE_RUN_STATES,
    NON_TERMINAL_RUN_STATES,
    PreviewMode,
    ReasonCode,
    RunPhase,
    RunState,
    RuntimeErrorCode,
)
from app.core.errors import ConflictError, ForbiddenError
from app.worker.preview_leases import (
    parse_preview_config,
    register_preview_viewer,
    unregister_preview_viewer,
)
from app.worker.process_io import ManagedRun
from app.worker.protocol import PreviewLeaseResponse

LOG = logging.getLogger("streamfusion.worker.supervisor")


def expire_lease_entry(entry: ManagedRun) -> None:
    """Signal this run. Only a legacy dedicated process may be terminated directly."""
    if entry.stop_requested or entry.actual_state not in ACTIVE_RUN_STATES:
        return
    entry.stop_requested = True
    entry.stop_event.set()
    entry.transition(
        RunState.STOPPING,
        RunPhase.LEASE_EXPIRED,
        reason_code=ReasonCode.LEASE_EXPIRED,
    )
    LOG.warning("Worker lease expired taskId=%s runId=%s", entry.request.taskId, entry.run_id)
    if entry.generation is None and entry.process is not None and entry.process.returncode is None:
        try:
            entry.process.kill()
        except ProcessLookupError:
            pass


def schedule_lease_expiry(
    entry: ManagedRun,
    deadline: datetime,
    *,
    on_expire: Callable[[ManagedRun], None],
    conflict_cls: type[ConflictError] = ConflictError,
) -> None:
    loop = asyncio.get_running_loop()
    remaining = (deadline - datetime.now(UTC)).total_seconds()
    if remaining <= 0 or (entry.lease_timer and entry.lease_timer.when() <= loop.time()):
        raise conflict_cls("run lease expired")
    if entry.lease_timer:
        entry.lease_timer.cancel()
    entry.request = entry.request.model_copy(update={"leaseExpiresAt": deadline})
    entry.lease_timer = loop.call_later(remaining, on_expire, entry)


def cancel_run_timers(entry: ManagedRun) -> None:
    if entry.lease_timer:
        entry.lease_timer.cancel()
        entry.lease_timer = None
    for timer in entry.preview_viewers.values():
        timer.cancel()
    entry.preview_viewers.clear()


def acquire_preview_for_entry(
    entry: ManagedRun,
    *,
    viewer_id: str | None,
    ttl_seconds: float,
    push_base_url: str | None,
    ffmpeg_bin: str | None,
    on_expire: Callable[[str, str], None],
    conflict_cls: type[ConflictError] = ConflictError,
) -> tuple[PreviewLeaseResponse, bool, dict[str, Any], asyncio.subprocess.Process | None]:
    mode, _raw_enabled, _fps = parse_preview_config(entry.request.spec)
    if mode == PreviewMode.OFF:
        raise ForbiddenError(
            "实时预览已在任务配置中关闭",
            code=RuntimeErrorCode.PREVIEW_DISABLED,
        )
    if entry.actual_state == RunState.STOPPED and entry.phase == RunPhase.COMPLETED:
        raise conflict_cls(
            "视频文件已分析完成",
            code=RuntimeErrorCode.PREVIEW_VIDEO_COMPLETED,
        )
    if entry.stop_requested or entry.actual_state not in NON_TERMINAL_RUN_STATES:
        raise conflict_cls(
            "任务当前未运行，无法开启实时预览",
            code=RuntimeErrorCode.PREVIEW_RUN_NOT_ACTIVE,
        )
    lease, should_send_cmd, cmd_payload, next_push, next_ffmpeg = register_preview_viewer(
        run_id=entry.run_id,
        lease_run_uuid=entry.request.runId,
        spec=entry.request.spec,
        viewers=entry.preview_viewers,
        current_push_base_url=entry.preview_push_base_url,
        current_ffmpeg_bin=entry.preview_ffmpeg_bin,
        viewer_id=viewer_id,
        ttl_seconds=ttl_seconds,
        push_base_url=push_base_url,
        ffmpeg_bin=ffmpeg_bin,
        on_expire=on_expire,
    )
    entry.preview_push_base_url = next_push
    entry.preview_ffmpeg_bin = next_ffmpeg
    return lease, should_send_cmd, cmd_payload, entry.process


def release_preview_for_entry(
    entry: ManagedRun,
    *,
    viewer_id: str,
) -> tuple[int, bool, asyncio.subprocess.Process | None]:
    remaining, should_disable = unregister_preview_viewer(
        spec=entry.request.spec,
        viewers=entry.preview_viewers,
        viewer_id=viewer_id,
    )
    return remaining, should_disable, entry.process


def expire_preview_viewer_for_entry(
    entry: ManagedRun,
    *,
    viewer_id: str,
) -> asyncio.subprocess.Process | None:
    remaining, should_disable = unregister_preview_viewer(
        spec=entry.request.spec,
        viewers=entry.preview_viewers,
        viewer_id=viewer_id,
    )
    if (
        should_disable
        and remaining == 0
        and entry.process is not None
        and entry.process.returncode is None
    ):
        return entry.process
    return None
