"""Bounded atomic evidence staging and delivery manifest persistence."""

from __future__ import annotations

import hashlib
import json
import os
from collections.abc import Sequence
from pathlib import Path
from time import monotonic
from typing import Any
from uuid import uuid4

import numpy as np
from numpy.typing import NDArray

from app.events.engine import TriggeredEvent
from app.rendering.drawer import encode_annotated_jpeg, encode_rgb_jpeg

_RESCAN_INTERVAL_SEC = 30.0


def _atomic_write(target: Path, data: bytes, *, sync: bool = True) -> None:
    target.parent.mkdir(parents=True, exist_ok=True)
    tmp = target.with_name(f".{target.name}.{uuid4().hex[:8]}.tmp")
    with tmp.open("wb") as handle:
        handle.write(data)
        if sync:
            handle.flush()
            os.fsync(handle.fileno())
    os.replace(tmp, target)


def _dir_bytes(root: Path) -> int:
    if not root.exists():
        return 0
    total = 0
    for path in root.rglob("*"):
        if path.is_file() and not path.is_symlink():
            try:
                total += path.stat().st_size
            except OSError:
                continue
    return total


class EvidencePackager:
    """Stages raw and annotated trigger frames atomically under a hard size cap."""

    def __init__(self, staging_dir: Path, *, max_bytes: int = 512 * 1024 * 1024) -> None:
        self.staging_dir = staging_dir.resolve()
        self.max_bytes = max(1024 * 1024, max_bytes)
        self._used_bytes_cache: int | None = None
        self._last_scan_mono: float = 0.0

    def _current_used_bytes(self, *, additional_bytes: int = 0) -> int:
        now = monotonic()
        if (
            self._used_bytes_cache is None
            or (now - self._last_scan_mono) >= _RESCAN_INTERVAL_SEC
            or (self._used_bytes_cache + additional_bytes) > self.max_bytes
        ):
            self._used_bytes_cache = _dir_bytes(self.staging_dir)
            self._last_scan_mono = now
        return self._used_bytes_cache

    def _record_written_bytes(self, count: int) -> None:
        if self._used_bytes_cache is not None:
            self._used_bytes_cache += count

    def stage_event(
        self,
        event: TriggeredEvent,
        *,
        frame_rgb: NDArray[np.uint8],
        raw_frame_rgb: NDArray[np.uint8] | None = None,
        regions: Sequence[dict[str, Any]] = (),
    ) -> dict[str, Any]:
        self.staging_dir.mkdir(parents=True, exist_ok=True)
        policy = event.evidence_policy
        event_dir = (self.staging_dir / event.run_id / event.event_id).resolve()
        images: list[dict[str, Any]] = []
        image_errors: dict[str, str] = {}

        if policy.save_raw_image or policy.save_annotated_image:
            if policy.save_raw_image:
                raw_source = raw_frame_rgb if raw_frame_rgb is not None else frame_rgb
                raw_bytes = encode_rgb_jpeg(raw_source)
                used_bytes = self._current_used_bytes(additional_bytes=len(raw_bytes))
                if used_bytes + len(raw_bytes) <= self.max_bytes:
                    raw_id = str(uuid4())
                    raw_path = event_dir / f"{raw_id}.jpg"
                    _atomic_write(raw_path, raw_bytes, sync=False)
                    self._record_written_bytes(len(raw_bytes))
                    images.append(
                        {
                            "imageId": raw_id,
                            "kind": "RAW_IMAGE",
                            "path": str(raw_path),
                            "sizeBytes": len(raw_bytes),
                            "sha256": hashlib.sha256(raw_bytes).hexdigest(),
                        }
                    )
                else:
                    image_errors["RAW_IMAGE"] = "STAGING_QUOTA_EXCEEDED"

            if policy.save_annotated_image:
                ann_bytes = encode_annotated_jpeg(frame_rgb, event.overlays, regions=regions)
                used_bytes = self._current_used_bytes(additional_bytes=len(ann_bytes))
                if used_bytes + len(ann_bytes) <= self.max_bytes:
                    ann_id = str(uuid4())
                    ann_path = event_dir / f"{ann_id}.jpg"
                    _atomic_write(ann_path, ann_bytes, sync=False)
                    self._record_written_bytes(len(ann_bytes))
                    images.append(
                        {
                            "imageId": ann_id,
                            "kind": "ANNOTATED_IMAGE",
                            "path": str(ann_path),
                            "sizeBytes": len(ann_bytes),
                            "sha256": hashlib.sha256(ann_bytes).hexdigest(),
                        }
                    )
                else:
                    image_errors["ANNOTATED_IMAGE"] = "STAGING_QUOTA_EXCEEDED"

        delivery: dict[str, Any] = {
            "eventId": event.event_id,
            "assignmentId": event.assignment_id,
            "taskVersion": event.task_version,
            "runId": event.run_id,
            "bindingId": event.binding_id,
            "scenarioCode": event.scenario_code,
            "subjectKey": event.subject_key,
            "observedAt": event.observed_at_utc.isoformat().replace("+00:00", "Z"),
            "ptsSec": round(event.pts_sec, 6),
            "frameIndex": event.frame_index,
            "sourceSessionId": event.source_session_id,
            "modelCode": event.model_code,
            "modelSha256": event.model_sha256,
            "confidence": round(event.confidence, 4),
            "reasonCode": event.reason_code,
            "evidencePolicy": {
                "saveRawImage": policy.save_raw_image,
                "saveAnnotatedImage": policy.save_annotated_image,
                "preRecordSeconds": policy.pre_record_seconds,
                "postRecordSeconds": policy.post_record_seconds,
            },
            "images": images,
            "imageErrors": image_errors,
        }
        event_dir.mkdir(parents=True, exist_ok=True)
        _atomic_write(
            event_dir / "delivery.json",
            json.dumps(delivery, ensure_ascii=False, indent=2).encode("utf-8"),
        )
        return delivery

    @staticmethod
    def mark_acked(staging_dir: Path, event_id: str) -> None:
        if not event_id or "/" in event_id or "\\" in event_id or ".." in event_id:
            return
        staging_root = staging_dir.resolve()
        for delivery_file in staging_root.glob(f"*/{event_id}/delivery.json"):
            try:
                event_dir = delivery_file.parent
                delivery_file.unlink(missing_ok=True)
                if event_dir.is_dir():
                    for orphan in list(event_dir.iterdir()):
                        if (
                            not orphan.is_symlink()
                            and orphan.is_file()
                            and (orphan.suffix in {".jpg", ".tmp"} or orphan.name.startswith("."))
                        ):
                            orphan.unlink(missing_ok=True)
                    if not any(event_dir.iterdir()):
                        event_dir.rmdir()
                    run_dir = event_dir.parent
                    if (
                        run_dir.is_dir()
                        and run_dir.resolve() != staging_root
                        and not any(run_dir.iterdir())
                    ):
                        run_dir.rmdir()
            except OSError:
                continue

    @staticmethod
    def load_unacked(staging_dir: Path, *, limit: int = 512) -> list[dict[str, Any]]:
        if not staging_dir.is_dir():
            return []
        candidates: list[tuple[int, str, Path]] = []
        for delivery_file in staging_dir.glob("*/*/delivery.json"):
            if delivery_file.is_symlink():
                continue
            try:
                mtime_ns = delivery_file.stat().st_mtime_ns
            except OSError:
                continue
            candidates.append((mtime_ns, delivery_file.as_posix(), delivery_file))
        candidates.sort()

        deliveries: list[dict[str, Any]] = []
        for _mtime, _pos, delivery_file in candidates:
            if len(deliveries) >= limit:
                break
            try:
                parsed = json.loads(delivery_file.read_text(encoding="utf-8"))
            except (OSError, ValueError):
                continue
            if isinstance(parsed, dict) and isinstance(parsed.get("eventId"), str):
                deliveries.append(parsed)
        return deliveries
