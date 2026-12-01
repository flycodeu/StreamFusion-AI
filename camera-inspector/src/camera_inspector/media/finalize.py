"""Finalize local images and clips after the sampling process has stopped."""

from __future__ import annotations

import threading
import time
from collections.abc import Callable, Sequence
from typing import BinaryIO

from camera_inspector.media.commands import media_executable
from camera_inspector.media.ffmpeg_observations import read_segment_index
from camera_inspector.media.model import EvidenceRecord, MediaSpec, SampleFrame, TriggerReceipt
from camera_inspector.process.managed import ManagedProcess, join_readers


class MediaEvidenceFinalizer:
    def __init__(self, spec: MediaSpec, cache_full: Callable[[], bool]) -> None:
        self.spec = spec
        self._cache_full = cache_full
        self.cleanup_confirmed = True

    def _auxiliary(
        self,
        args: list[str],
        deadline: float,
        stop_event: threading.Event,
        payload: bytes | None = None,
    ) -> bool:
        if not self.cleanup_confirmed or stop_event.is_set() or time.monotonic() >= deadline:
            return False
        args[0] = media_executable(args[0])
        process = ManagedProcess(
            args, cwd=self.spec.output_dir, external_supervision=self.spec.external_supervision
        )

        def drain(stream: BinaryIO, stderr: bool) -> None:
            try:
                while data := stream.read(4096):
                    if stderr:
                        process.record_stderr(data)
            except (OSError, ValueError):
                pass

        def write() -> None:
            try:
                if payload is not None:
                    view = memoryview(payload)
                    while view:
                        written = process.stdin.write(view)
                        if written is None or written <= 0:
                            break
                        view = view[written:]
                process.stdin.close()
            except (OSError, ValueError):
                pass

        threads: list[threading.Thread] = []
        success = False
        try:
            process.mark_stage("EVIDENCE")
            threads = [
                threading.Thread(target=drain, args=(process.stdout, False), daemon=True),
                threading.Thread(target=drain, args=(process.stderr, True), daemon=True),
                threading.Thread(target=write, daemon=True),
            ]
            for thread in threads:
                thread.start()
            deadline = min(deadline, time.monotonic() + self.spec.evidence_timeout_seconds)
            while process.poll() is None and time.monotonic() < deadline:
                if stop_event.is_set() or self._cache_full():
                    break
                time.sleep(0.02)
            success = process.poll() == 0
        finally:
            try:
                result = process.stop(grace_seconds=0, kill_seconds=self.spec.kill_seconds)
                joined = join_readers(threads, self.spec.reader_join_seconds)
                confirmed = result.cleanup_confirmed and joined
                self.cleanup_confirmed &= confirmed
            finally:
                process.close()
        return success and confirmed

    def finalize(
        self,
        triggers: Sequence[tuple[TriggerReceipt, SampleFrame]],
        deadline: float,
        stop_event: threading.Event,
        *,
        allow_processes: bool,
    ) -> list[EvidenceRecord]:
        segments = read_segment_index(self.spec.output_dir, self.spec.max_cache_files)
        records: list[EvidenceRecord] = []
        for receipt, frame in triggers:
            record = EvidenceRecord(
                trigger_id=receipt.trigger_id,
                sample_index=frame.index,
                frame_sha256=frame.sha256,
                frame_pts_seconds=frame.pts_seconds,
                requested_start=receipt.requested_start,
                requested_end=receipt.requested_end,
            )
            records.append(record)
            selected = [
                (path, start, end)
                for path, start, end in segments
                if end > receipt.requested_start and start < receipt.requested_end
            ]
            if selected:
                record.segment_paths = [item[0] for item in selected]
                record.actual_start = selected[0][1]
                record.actual_end = selected[-1][2]
                record.missing_pre = max(0, record.actual_start - receipt.requested_start)
                record.missing_post = max(0, receipt.requested_end - record.actual_end)
                record.keyframe_offset_seconds = record.actual_start - receipt.requested_start
                if record.missing_pre or record.missing_post:
                    record.reason_codes.append("CLIP_WINDOW_INCOMPLETE")
                if any(right[1] - left[2] > 0.1 for left, right in zip(selected, selected[1:])):
                    record.reason_codes.append("CLIP_SEGMENT_GAP")
            else:
                record.reason_codes.append("CLIP_UNAVAILABLE")
            if (
                not allow_processes
                or not self.cleanup_confirmed
                or stop_event.is_set()
                or time.monotonic() >= deadline
            ):
                record.reason_codes.append("EVIDENCE_NOT_FINALIZED")
                continue
            if self._cache_full():
                record.reason_codes.append("EVIDENCE_CACHE_LIMIT")
                continue
            image_path = self.spec.output_dir / f"trigger-{receipt.trigger_id}.png"
            args = [
                self.spec.ffmpeg_path,
                "-hide_banner",
                "-loglevel",
                "error",
                "-protocol_whitelist",
                "pipe",
                "-f",
                "rawvideo",
                "-pixel_format",
                "rgb24",
                "-video_size",
                f"{frame.width}x{frame.height}",
                "-i",
                "pipe:0",
                "-frames:v",
                "1",
                "-threads",
                "1",
                str(image_path),
            ]
            if self._auxiliary(args, deadline, stop_event, frame.rgb):
                record.frame_path = image_path
            else:
                record.reason_codes.append("TRIGGER_FRAME_WRITE_FAILED")
            if not selected:
                continue
            if not self.cleanup_confirmed or stop_event.is_set() or time.monotonic() >= deadline:
                record.reason_codes.append("EVIDENCE_NOT_FINALIZED")
                continue
            listing = self.spec.output_dir / f"clip-{receipt.trigger_id}.txt"
            listing.write_text(
                "".join(f"file '{path.name}'\n" for path, _, _ in selected), encoding="utf-8"
            )
            clip = self.spec.output_dir / f"clip-{receipt.trigger_id}.mkv"
            args = [
                self.spec.ffmpeg_path,
                "-hide_banner",
                "-loglevel",
                "error",
                "-protocol_whitelist",
                "file",
                "-f",
                "concat",
                "-safe",
                "1",
                "-i",
                str(listing),
                "-map",
                "0:v:0",
                "-c:v",
                "copy",
                str(clip),
            ]
            if not self._cache_full() and self._auxiliary(args, deadline, stop_event):
                record.clip_path = clip
            else:
                record.reason_codes.append("CLIP_WRITE_FAILED")
        return records
