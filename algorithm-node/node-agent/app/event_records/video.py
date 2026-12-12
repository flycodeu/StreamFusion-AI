"""Accept final MP4 evidence independently of the immutable alarm and image delivery."""

from __future__ import annotations

import hashlib
import json
from collections.abc import Sequence
from pathlib import Path
from typing import Any, Literal

from pydantic import BaseModel, ConfigDict, Field, ValidationError

from app.config.settings import Settings
from app.event_records.handover_images import (
    _UUID_RE,
    EventHandoverConflict,
    EventHandoverError,
    atomic_copy_bytes,
)
from app.event_records.models import NodeEventRecord, NodeEventVideo, ResultRunOrigin
from app.storage.seaweedfs import MAX_READ_BYTES
from app.tasks.db import db_session
from app.tasks.models import TaskHistoryRecord


class Clip(BaseModel):
    model_config = ConfigDict(strict=True, extra="forbid")

    evidenceId: str = Field(pattern=_UUID_RE.pattern)
    state: Literal["READY", "PARTIAL", "MISSING"]
    preMs: int = Field(ge=0, le=300000)
    postMs: int = Field(ge=0, le=300000)
    sizeBytes: int | None = Field(default=None, gt=0, le=MAX_READ_BYTES)
    sha256: str | None = Field(default=None, pattern="^[a-f0-9]{64}$")
    errorCode: str | None = Field(default=None, pattern="^[A-Z][A-Z0-9_]{0,63}$")
    path: str | None = Field(default=None, max_length=4096)

    def validate_coverage(self, pre_ms: int, post_ms: int) -> None:
        if self.preMs > pre_ms or self.postMs > post_ms:
            raise EventHandoverError("clip exceeds authorized interval")
        if self.state == "MISSING":
            if (
                self.preMs
                or self.postMs
                or self.path
                or self.sizeBytes
                or self.sha256
                or not self.errorCode
            ):
                raise EventHandoverError("invalid missing clip")
            return
        if not self.path or not self.sha256 or not self.sizeBytes or not self.preMs + self.postMs:
            raise EventHandoverError("incomplete video manifest")
        full = self.preMs == pre_ms and self.postMs == post_ms
        if full != (self.state == "READY") or (full and self.errorCode):
            raise EventHandoverError("clip coverage and state disagree")


def _authorized_interval(event: NodeEventRecord) -> tuple[int, int]:
    # History is tied to the original platform. A new assignment can reuse the same IDs.
    origin = ResultRunOrigin.objects.filter(
        run_id=event.run_id,
        protocol=2,
        source_key=event.origin_key,
        assignment_id=event.assignment_id,
        task_version=event.task_version,
    ).first()
    if (
        event.source_type != "PLATFORM"
        or event.result_protocol != 2
        or not origin
        or (event.result_metadata.get("resultKind", "ALARM") != "ALARM")
    ):
        raise EventHandoverConflict("video requires an authorized platform alarm")
    history = TaskHistoryRecord.objects.filter(
        source=origin.source_key,
        assignment_id=origin.assignment_id,
        version=origin.task_version,
        epoch=origin.epoch,
        task_id=origin.task_id,
    ).first()
    if not history or hashlib.sha256(history.spec.encode()).hexdigest() != history.digest:
        raise EventHandoverConflict("video requires the original assignment snapshot")
    try:
        spec = json.loads(history.spec)
    except ValueError:
        raise EventHandoverConflict("invalid assignment snapshot") from None
    if (
        not isinstance(spec, dict)
        or spec.get("schemaVersion") != "2.2"
        or spec.get("sourceOrigin") != "PLATFORM"
        or spec.get("taskId") != origin.task_id
        or spec.get("assignmentId") != origin.assignment_id
        or spec.get("taskVersion") != origin.task_version
        or spec.get("assignmentEpoch") != origin.epoch
        or not isinstance(spec.get("camera"), dict)
        or spec["camera"].get("cameraId") != origin.camera_id
        or not isinstance(spec.get("scenarios"), list)
    ):
        raise EventHandoverConflict("video assignment does not match the run")
    for binding in spec["scenarios"]:
        if (
            isinstance(binding, dict)
            and binding.get("taskScenarioId") == event.binding_id
            and binding.get("scenarioCode") == event.scenario_code
            and isinstance(binding.get("evidence"), dict)
        ):
            policy = binding["evidence"]
            pre, post = policy.get("preRecordSeconds"), policy.get("postRecordSeconds")
            if (
                policy.get("recordingAuthorized") is True
                and type(pre) is int
                and type(post) is int
                and 0 <= pre <= 300
                and 0 <= post <= 300
                and pre + post > 0
            ):
                return 1000 * pre, 1000 * post
    raise EventHandoverConflict("no video grant on this binding")


def video_path(settings: Settings, event_id: str, evidence_id: str) -> Path:
    if not _UUID_RE.fullmatch(event_id) or not _UUID_RE.fullmatch(evidence_id):
        raise EventHandoverError("invalid video identity")
    path = settings.work_dir.resolve() / "agent-video-staging" / event_id / f"{evidence_id}.mp4"
    if path.resolve() != path:
        raise EventHandoverError("video staging path redirected")
    return path


def read_clip(path: Path, manifest: dict[str, Any]) -> bytes:
    size = manifest["sizeBytes"]
    if not 0 < size <= MAX_READ_BYTES or not path.is_file() or path.stat().st_size != size:
        raise EventHandoverError("invalid clip size")
    with path.open("rb") as handle:
        data = handle.read(size + 1)
    if (
        len(data) != size
        or data[4:8] != b"ftyp"
        or hashlib.sha256(data).hexdigest() != manifest["sha256"]
    ):
        raise EventHandoverError("invalid MP4 evidence")
    return data


def _staging_bytes(target: Path) -> int:
    used = 0
    for path in target.parent.parent.glob("*/*"):
        try:
            if path != target and path.resolve() == path and path.is_file():
                used += path.stat().st_size
        except FileNotFoundError:
            # The asynchronous uploader can retire another event during this scan.
            continue
    return used


def _copy_clip(
    settings: Settings, event: NodeEventRecord, clip: Clip, roots: Sequence[Path]
) -> str:
    source = Path(clip.path or "")
    if (
        not source.is_absolute()
        or source.resolve() != source
        or not _UUID_RE.fullmatch(event.run_id)
        or not any(
            source == root / event.run_id / event.event_id / f"{clip.evidenceId}.mp4"
            for root in roots
        )
    ):
        raise EventHandoverConflict("invalid runtime video location")
    try:
        target = video_path(settings, event.event_id, clip.evidenceId)
        if _staging_bytes(target) + (clip.sizeBytes or 0) > settings.evidence_staging_max_bytes:
            return "VIDEO_STAGING_FULL"
        data = read_clip(source, clip.model_dump())
        atomic_copy_bytes(target, data)
        return ""
    except EventHandoverError:
        return "VIDEO_HANDOVER_INVALID"
    except OSError:
        return "VIDEO_STAGING_IO_ERROR"


def stage_video(
    settings: Settings, event: NodeEventRecord, raw: object, roots: Sequence[Path]
) -> None:
    """The collector is serialized. ACK the Runtime only after this row is durable."""
    try:
        clip = Clip.model_validate(raw)
    except ValidationError:
        raise EventHandoverError("invalid video manifest") from None
    manifest = clip.model_dump(exclude={"path"}, exclude_none=True)
    with db_session():
        clip.validate_coverage(*_authorized_interval(event))
        prior = NodeEventVideo.objects.filter(event=event).first()
        if prior:
            if prior.manifest != manifest:
                raise EventHandoverConflict("conflicting video delivery")
            return
        if NodeEventVideo.objects.filter(evidence_id=clip.evidenceId).exists():
            raise EventHandoverConflict("video identity already assigned")
    reason = "" if clip.state == "MISSING" else _copy_clip(settings, event, clip, roots)
    with db_session():
        NodeEventVideo.objects.create(
            event=event,
            evidence_id=clip.evidenceId,
            manifest=manifest,
            bucket=settings.s3_bucket.strip() or "node-evidence",
            state="PENDING_SEND" if reason or clip.state == "MISSING" else "PENDING_UPLOAD",
            missing_reason=reason,
        )
