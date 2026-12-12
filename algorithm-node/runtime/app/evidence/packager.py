"""Bounded atomic evidence staging and delivery manifest persistence."""

from __future__ import annotations

import hashlib
import json
import logging
import os
import sys
from collections.abc import Callable, Iterator, Sequence
from concurrent.futures import Future
from contextlib import contextmanager
from math import isfinite
from pathlib import Path
from threading import RLock
from time import monotonic, sleep
from typing import Any
from uuid import uuid4

import numpy as np
from numpy.typing import NDArray

from app.events.engine import TriggeredEvent
from app.evidence.capture_worker import CaptureWorker
from app.evidence.recorder import AlarmRecorder, missing_clip
from app.evidence.video_files import clip_path, finalize_video
from app.rendering.drawer import encode_annotated_jpeg, encode_rgb_jpeg

LOG = logging.getLogger(__name__)
VideoResult = Future[tuple[dict[str, Any], bytes | None]]


class StagingQuotaExceeded(OSError):
    pass


@contextmanager
def _lock_staging(root: Path) -> Iterator[None]:
    """Serialize quota checks and writes across Worker processes with a short wait budget."""
    root.mkdir(parents=True, exist_ok=True)
    with (root / ".quota.lock").open("a+b") as handle:
        handle.seek(0)
        deadline = monotonic() + 0.1
        while True:
            try:
                if sys.platform == "win32":
                    import msvcrt

                    msvcrt.locking(handle.fileno(), msvcrt.LK_NBLCK, 1)
                else:
                    import fcntl

                    fcntl.flock(handle.fileno(), fcntl.LOCK_EX | fcntl.LOCK_NB)
                break
            except OSError:
                if monotonic() >= deadline:
                    raise
                sleep(0.01)
        yield


def _atomic_write(target: Path, data: bytes, *, sync: bool = True) -> None:
    target.parent.mkdir(parents=True, exist_ok=True)
    tmp = target.with_name(f".{target.name}.{uuid4().hex[:8]}.tmp")
    try:
        with tmp.open("wb") as handle:
            handle.write(data)
            if sync:
                handle.flush()
                os.fsync(handle.fileno())
        os.replace(tmp, target)
    finally:
        tmp.unlink(missing_ok=True)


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

    def __init__(
        self,
        staging_dir: Path,
        *,
        max_bytes: int = 512 * 1024 * 1024,
        recorder: AlarmRecorder | None = None,
    ) -> None:
        self.recorder = recorder
        self._commit = RLock()
        self._closed = False
        self.staging_dir = staging_dir.resolve()
        self.max_bytes = max(1024 * 1024, max_bytes)

    def close(self) -> None:
        with self._commit:
            self._closed = True

    def _write_staged(self, path: Path, data: bytes, *, sync: bool = True) -> None:
        with self._commit, _lock_staging(self.staging_dir):
            if self._closed:
                raise OSError("run closed")
            try:
                replaced_bytes = path.stat().st_size
            except FileNotFoundError:
                replaced_bytes = 0
            if _dir_bytes(self.staging_dir) - replaced_bytes + len(data) > self.max_bytes:
                raise StagingQuotaExceeded("runtime result staging quota exceeded")
            _atomic_write(path, data, sync=sync)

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
        if event.result_kind == "RECOGNITION":
            delivery["resultKind"] = event.result_kind
        elif policy.recording_authorized and (
            policy.pre_record_seconds or policy.post_record_seconds
        ):
            delivery["videoPending"] = True
        if event.output is not None:
            delivery["output"] = event.output.to_wire()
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
        final_path = event_dir / "delivery.json"
        delivery["imageErrors"] = {kind: "CAPTURE_INTERRUPTED" for kind, _ in requests}
        self._write_staged(intent_path if requests else final_path, json.dumps(delivery).encode())
        # Register before the quota can close the segment. The image and video workers
        # may finish in either order, but the image manifest must always be delivered first.
        video: VideoResult | None = None
        if delivery.get("videoPending"):
            video = VideoResult()
            if self.recorder:
                self.recorder.request(event, lambda info, data: video.set_result((info, data)))
            else:
                video.set_result((missing_clip("VIDEO_NOT_AVAILABLE"), None))
        if not requests:
            self._publish_images(delivery, final_path, video, on_delivery)
            return delivery

        def finish(*, skipped: bool = False) -> dict[str, Any]:
            completed = self._write_images(
                delivery, event_dir, event, frame_rgb, source, regions, skipped=skipped
            )
            self._publish_images(completed, final_path, video, on_delivery)
            return completed

        if capture is None or on_delivery is None:
            return finish()
        # Publish the durable metadata before allowing the background encoder to start.
        summary = {**delivery, "images": [], "capturePending": True, "imageErrors": {}}
        on_delivery(summary)

        if not capture.submit(finish):
            finish(skipped=True)
        return summary

    def _publish_images(
        self,
        delivery: dict[str, Any],
        manifest: Path,
        video: VideoResult | None,
        send: Callable[[dict[str, Any]], None] | None,
    ) -> None:
        if send:
            send(delivery)
        if video is None:
            return

        def complete(result: VideoResult) -> None:
            with self._commit:
                if self._closed:
                    return
                info, data = result.result()
                final = finalize_video(manifest, delivery, info, data, self._write_staged)
                if send:
                    send(final)

        video.add_done_callback(complete)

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
    ) -> dict[str, Any]:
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
                path = event_dir / f"{image_id}.jpg"
                self._write_staged(path, data, sync=False)
                delivery["images"].append(
                    {
                        "imageId": image_id,
                        "kind": kind,
                        "path": str(path),
                        "sizeBytes": len(data),
                        "sha256": hashlib.sha256(data).hexdigest(),
                    }
                )
            except StagingQuotaExceeded:
                errors[kind] = "STAGING_QUOTA_EXCEEDED"
            except Exception as exc:
                errors[kind] = "IMAGE_CAPTURE_FAILED"
                LOG.warning(
                    "Capture failed eventId=%s kind=%s error=%s",
                    event.event_id,
                    kind,
                    type(exc).__name__,
                )
        delivery["imageErrors"] = errors
        intent = event_dir / "intent.json"
        try:
            self._write_staged(intent, json.dumps(delivery).encode())
        except OSError:
            LOG.exception(
                "Cannot finalize delivery eventId=%s runId=%s", event.event_id, event.run_id
            )
            # Publish the durable intent if final metadata could not replace it.
            delivery = json.loads(intent.read_bytes())
        with self._commit:
            if self._closed:
                raise OSError("run closed")
            intent.replace(event_dir / "delivery.json")
        return delivery

    @staticmethod
    def recover_intents(
        staging_dir: Path,
        run_id: str | None = None,
        *,
        on_recovered: Callable[[dict[str, Any]], None] | None = None,
    ) -> None:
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

        for manifest in staging_dir.glob(f"{run_id or '*'}/*/delivery.json"):
            if manifest.is_symlink():
                continue
            try:
                saved = _read_manifest(manifest)
                if saved.pop("videoPending", False):
                    path = clip_path(manifest)
                    path.unlink(missing_ok=True)
                    saved["video"] = {**missing_clip("VIDEO_INTERRUPTED"), "evidenceId": path.stem}
                    _atomic_write(manifest, json.dumps(saved).encode())
                if on_recovered is not None:
                    on_recovered(saved)
            except (OSError, ValueError):
                LOG.warning("Cannot recover video manifest eventId=%s", manifest.parent.name)

    @staticmethod
    def mark_acked(staging_dir: Path, event_id: str) -> None:
        if not event_id or "/" in event_id or "\\" in event_id or ".." in event_id:
            return
        staging_root = staging_dir.resolve()
        for delivery_file in staging_root.glob(f"*/{event_id}/delivery.json"):
            try:
                event_dir = delivery_file.parent
                if delivery_file.is_symlink() or event_dir.resolve() != event_dir:
                    continue
                clip_path(delivery_file).unlink(missing_ok=True)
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
                parsed = _read_manifest(delivery_file)
            except (OSError, ValueError):
                continue
            if isinstance(parsed, dict) and isinstance(parsed.get("eventId"), str):
                deliveries.append(parsed)
        return deliveries


def _read_manifest(path: Path) -> dict[str, Any]:
    with path.open("rb") as handle:
        data = handle.read(1024 * 1024 + 1)
    if len(data) > 1024 * 1024:
        raise ValueError("oversized evidence manifest")
    saved = json.loads(data)
    if not isinstance(saved, dict) or not isinstance(saved.get("eventId"), str):
        raise ValueError("malformed evidence manifest")
    return saved
