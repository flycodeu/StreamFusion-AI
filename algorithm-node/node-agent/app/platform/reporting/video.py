"""Send verified alarm video without occupying image, OPEN, or heartbeat connections."""

from __future__ import annotations

import hashlib
import http.client
import json
import logging
from datetime import UTC, datetime, timedelta
from typing import Any, Literal

from django.db.models import Q
from pydantic import BaseModel, ConfigDict, Field

from app.archive.uploader import client_from_settings
from app.config.settings import Settings
from app.event_records.models import NodeEventVideo
from app.event_records.video import read_clip, video_path
from app.nodes.sources import source_key
from app.platform.reporting.batch import HORIZON
from app.platform.reporting.sender import MAX_REPORT_RETRIES
from app.platform.transport.client import PlatformClient, RejectedRequest
from app.storage.seaweedfs import StorageError
from app.tasks.db import db_session

LOG = logging.getLogger("streamfusion.video_delivery")
MAX_VIDEO_UPLOAD_RETRIES = 5


class _Receipt(BaseModel):
    model_config = ConfigDict(strict=True, extra="forbid")
    eventId: str
    evidenceId: str
    code: str | None = Field(default=None, pattern="^[A-Za-z0-9_.-]{1,64}$")


class UploadAuthorization(_Receipt):
    status: Literal["AUTHORIZED", "DUPLICATE", "RETRY", "REJECTED"]


class VideoReceipt(_Receipt):
    status: Literal["ACCEPTED", "DUPLICATE", "RETRY", "REJECTED"]


def _upload(settings: Settings, clip: NodeEventVideo) -> None:
    s3 = client_from_settings(settings)
    if not s3 or s3.bucket != clip.bucket:
        raise StorageError("VIDEO_BUCKET_UNAVAILABLE")
    key = f"videos/{clip.event_id}/{clip.evidence_id}.mp4"
    path = video_path(settings, clip.event_id, clip.evidence_id)
    data = read_clip(path, clip.manifest)
    s3.put_object(key, data, content_type="video/mp4")
    del data
    fetched = s3.get_object(key)
    if (
        len(fetched) != clip.manifest["sizeBytes"]
        or hashlib.sha256(fetched).hexdigest() != clip.manifest["sha256"]
    ):
        raise StorageError("VIDEO_VERIFICATION_FAILED")


def _report(client: PlatformClient, clip: NodeEventVideo) -> VideoReceipt | UploadAuthorization:
    event = clip.event
    body: dict[str, Any] = {
        "schemaVersion": "1.0",
        "eventId": event.pk,
        "runId": event.run_id,
        "bindingId": event.binding_id,
        "evidenceId": clip.evidence_id,
    }
    if clip.missing_reason:
        body.update(state="MISSING", preMs=0, postMs=0, errorCode=clip.missing_reason)
    else:
        body.update(clip.manifest)
    preflight = clip.state == "PENDING_UPLOAD"
    send = client.authorize_video if preflight else client.result_video
    raw = json.loads(send(body))
    model = UploadAuthorization if preflight else VideoReceipt
    receipt = model.model_validate(raw.get("data") if isinstance(raw, dict) else None)
    if receipt.eventId != event.pk or receipt.evidenceId != clip.evidence_id:
        raise ValueError("VIDEO_RECEIPT_MISMATCH")
    return receipt


def _update(settings: Settings, clip: NodeEventVideo, state: str, **fields: Any) -> bool:
    with db_session():
        changed = NodeEventVideo.objects.filter(
            pk=clip.pk, state=clip.state, retry_count=clip.retry_count
        ).update(state=state, **fields)
    if changed and clip.state == "PENDING_UPLOAD" and state != clip.state:
        _cleanup(settings, clip)
    return bool(changed)


def _cleanup(settings: Settings, clip: NodeEventVideo) -> None:
    try:
        path = video_path(settings, clip.event_id, clip.evidence_id)
        path.unlink(missing_ok=True)
        if path.parent.exists():
            path.parent.rmdir()
    except (ValueError, OSError):
        LOG.warning("Video staging cleanup deferred eventId=%s", clip.pk)


def _retire_upload(settings: Settings, clip: NodeEventVideo, reason: str) -> None:
    _update(
        settings,
        clip,
        "PENDING_SEND",
        missing_reason=reason,
        retry_count=0,
        last_error=reason,
        next_retry_at=None,
    )


def _retry(
    settings: Settings,
    clip: NodeEventVideo,
    code: str,
    retry_after: int = 0,
    *,
    rejected: bool = False,
    upload_failed: bool = False,
) -> None:
    attempts = clip.retry_count + 1
    LOG.warning(
        "Video delivery eventId=%s runId=%s stage=%s attempt=%s error=%s",
        clip.pk,
        clip.event.run_id,
        clip.state,
        attempts,
        code,
    )
    if upload_failed and attempts >= MAX_VIDEO_UPLOAD_RETRIES:
        _retire_upload(settings, clip, "VIDEO_UPLOAD_FAILED")
    elif rejected or attempts >= MAX_REPORT_RETRIES:
        _update(settings, clip, "FAILED", last_error=code, retry_count=attempts, next_retry_at=None)
    else:
        delay = max(retry_after, min(300, 2**attempts))
        _update(
            settings,
            clip,
            clip.state,
            retry_count=attempts,
            last_error=code,
            next_retry_at=datetime.now(UTC) + timedelta(seconds=delay),
        )


def process_pending_videos(client: PlatformClient) -> int:
    """One clip per poll. Require a fresh authorization before every S3 upload attempt."""
    if client.result_protocol != 2:
        return 0
    now = datetime.now(UTC)
    expired = Q(created_at__lt=now - HORIZON)
    ready = Q(event__acked_at__isnull=False) & (
        Q(next_retry_at__isnull=True) | Q(next_retry_at__lte=now)
    )
    refused = Q(event__acked_at__isnull=True, event__platform_state__in=("FAILED", "CONFLICT"))
    with db_session():
        clip = (
            NodeEventVideo.objects.select_related("event")
            .filter(
                event__source_type="PLATFORM",
                event__origin_key=source_key(client.settings),
                event__result_protocol=2,
                state__in=("PENDING_UPLOAD", "PENDING_SEND"),
            )
            .filter(expired | ready | refused)
            .order_by("created_at")
            .first()
        )
    if not clip:
        return 0
    if clip.created_at < now - HORIZON or not clip.event.acked_at:
        reason = "VIDEO_REPLAY_EXPIRED" if clip.created_at < now - HORIZON else "OPEN_REJECTED"
        return int(_update(client.settings, clip, "FAILED", last_error=reason, next_retry_at=None))
    try:
        receipt = _report(client, clip)
        if receipt.status == "AUTHORIZED":
            try:
                _upload(client.settings, clip)
            except (OSError, ValueError, http.client.HTTPException, StorageError) as exc:
                _retry(client.settings, clip, type(exc).__name__, upload_failed=True)
                return 0
            _retire_upload(client.settings, clip, "")
            return 1
        if receipt.status in ("ACCEPTED", "DUPLICATE"):
            _update(
                client.settings,
                clip,
                "ACKED",
                acked_at=datetime.now(UTC),
                last_error="",
                next_retry_at=None,
            )
            return 1
        _retry(
            client.settings,
            clip,
            receipt.code or receipt.status,
            rejected=receipt.status == "REJECTED",
        )
    except RejectedRequest as exc:
        _retry(
            client.settings,
            clip,
            f"HTTP_{exc.status}",
            exc.retry_after,
            rejected=exc.status in (400, 413),
        )
    except (OSError, ValueError, http.client.HTTPException) as exc:
        _retry(client.settings, clip, type(exc).__name__)
    return 0
