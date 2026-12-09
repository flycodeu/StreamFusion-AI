"""Bounded atomic evidence staging and delivery manifest persistence."""

from __future__ import annotations

import hashlib
import json
import logging
import os
from collections.abc import Callable, Sequence
from math import isfinite
from pathlib import Path
from time import monotonic
from typing import Any
from uuid import uuid4

import numpy as np
from numpy.typing import NDArray

from app.events.engine import TriggeredEvent
from app.evidence.capture_worker import CaptureWorker
from app.rendering.drawer import encode_annotated_jpeg, encode_rgb_jpeg

LOG = logging.getLogger(__name__)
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
        capture: CaptureWorker | None = None,
        on_delivery: Callable[[dict[str, Any]], None] | None = None,
    ) -> dict[str, Any]:
        policy = event.evidence_policy
        event_dir = (self.staging_dir / event.run_id / event.event_id).resolve()
        source = raw_frame_rgb if raw_frame_rgb is not None else frame_rgb
        ih, iw = frame_rgb.shape[:2]
        boxes = []
        for det in sorted(
            event.detections, key=lambda d: (-d.confidence, d.label, d.bbox.x1, d.bbox.y1)
        ):
            b = det.bbox
            coords = [b.x1 / iw, b.y1 / ih, b.x2 / iw, b.y2 / ih]
            if not all(isfinite(x) for x in coords):
                continue
            xyxy = [max(0.0, min(1.0, x)) for x in coords]
            if xyxy[0] < xyxy[2] and xyxy[1] < xyxy[3]:
                boxes.append({"labelCode": det.label, "confidence": det.confidence, "xyxy": xyxy})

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
            "sourceWidth": int(source.shape[1]),
            "sourceHeight": int(source.shape[0]),
            "boxes": boxes[:16],
            "totalBoxCount": len(boxes),
            "images": [],
            "imageErrors": {},
        }
        requests = [
            (kind, str(uuid4()))
            for kind, enabled in (
                ("RAW_IMAGE", policy.save_raw_image),
                ("ANNOTATED_IMAGE", policy.save_annotated_image),
            )
            if enabled
        ]
        delivery["reservedImages"] = dict(requests)
        # A terminated encoder leaves a durable event with explicit per-image gaps.
        intent_path = event_dir / "intent.json"
        if requests:
            delivery["imageErrors"] = {kind: "CAPTURE_INTERRUPTED" for kind, _ in requests}
            try:
                _atomic_write(intent_path, json.dumps(delivery).encode())
            except OSError:
                # Also offer the summary to the live Agent if the staging device is unavailable.
                LOG.exception(
                    "Cannot stage event intent eventId=%s runId=%s", event.event_id, event.run_id
                )
                delivery["imageErrors"] = {kind: "STAGING_IO_ERROR" for kind, _ in requests}
                if on_delivery is not None:
                    on_delivery(delivery)
                return delivery

        def finish(*, skipped: bool = False) -> dict[str, Any]:
            self._write_images(
                delivery, event_dir, event, frame_rgb, source, regions, skipped=skipped
            )
            if on_delivery is not None:
                on_delivery(delivery)
            return delivery

        if not requests or capture is None or on_delivery is None:
            return finish()
        # Publish the durable metadata before allowing the background encoder to start.
        summary = {**delivery, "images": [], "capturePending": True, "imageErrors": {}}
        on_delivery(summary)

        if not capture.submit(finish):
            finish(skipped=True)
        return summary

    def _write_images(
        self,
        delivery: dict[str, Any],
        event_dir: Path,
        event: TriggeredEvent,
        frame_rgb: NDArray[np.uint8],
        source: NDArray[np.uint8],
        regions: Sequence[dict[str, Any]],
        *,
        skipped: bool,
    ) -> None:
        errors: dict[str, str] = {}
        for kind, image_id in delivery["reservedImages"].items():
            if skipped:
                errors[kind] = "EVIDENCE_QUEUE_FULL"
                continue
            try:
                data = (
                    encode_rgb_jpeg(source)
                    if kind == "RAW_IMAGE"
                    else encode_annotated_jpeg(frame_rgb, event.overlays, regions=regions)
                )
                if (
                    self._current_used_bytes(additional_bytes=len(data)) + len(data)
                    > self.max_bytes
                ):
                    errors[kind] = "STAGING_QUOTA_EXCEEDED"
                    continue
                path = event_dir / f"{image_id}.jpg"
                _atomic_write(path, data, sync=False)
                self._record_written_bytes(len(data))
                delivery["images"].append(
                    {
                        "imageId": image_id,
                        "kind": kind,
                        "path": str(path),
                        "sizeBytes": len(data),
                        "sha256": hashlib.sha256(data).hexdigest(),
                    }
                )
            except Exception as exc:
                errors[kind] = "IMAGE_CAPTURE_FAILED"
                LOG.warning(
                    "Capture failed eventId=%s kind=%s error=%s",
                    event.event_id,
                    kind,
                    type(exc).__name__,
                )
        delivery["imageErrors"] = errors
        try:
            _atomic_write(event_dir / "delivery.json", json.dumps(delivery).encode())
            (event_dir / "intent.json").unlink(missing_ok=True)
        except OSError:
            LOG.exception(
                "Cannot finalize delivery eventId=%s runId=%s", event.event_id, event.run_id
            )

    @staticmethod
    def recover_intents(staging_dir: Path, run_id: str | None = None) -> None:
        # Call only at supervisor startup or after the owning worker exits.
        for intent in staging_dir.glob(f"{run_id or '*'}/*/intent.json"):
            final = intent.with_name("delivery.json")
            try:
                if final.exists():
                    intent.unlink(missing_ok=True)
                else:
                    intent.replace(final)
            except FileNotFoundError:
                continue

    @staticmethod
    def mark_acked(staging_dir: Path, event_id: str) -> None:
        if not event_id or "/" in event_id or "\\" in event_id or ".." in event_id:
            return
        staging_root = staging_dir.resolve()
        for delivery_file in staging_root.glob(f"*/{event_id}/delivery.json"):
            try:
                event_dir = delivery_file.parent
                (event_dir / "intent.json").unlink(missing_ok=True)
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
