"""One FFmpeg reader, bounded sampling and local evidence for F02 experiments."""

from __future__ import annotations

import math
import threading
import time
from dataclasses import asdict
from typing import BinaryIO, Literal
from uuid import uuid4

from camera_inspector.errors import InspectionError
from camera_inspector.media.commands import ffmpeg_command
from camera_inspector.media.ffmpeg_observations import (
    is_decode_error,
    parse_frame,
)
from camera_inspector.media.finalize import MediaEvidenceFinalizer
from camera_inspector.media.model import (
    EvidenceRecord,
    MediaReport,
    MediaSpec,
    ProcessSummary,
    SampleFrame,
    TriggerReceipt,
)
from camera_inspector.media.samples import SampleBuffer
from camera_inspector.process.managed import ManagedProcess, ProcessExit, join_readers


class MediaSession:
    """A single-use session. Call run in its own thread and poll samples separately."""

    def __init__(self, spec: MediaSpec) -> None:
        self.spec = spec
        self._lock = threading.RLock()
        self._samples = SampleBuffer(spec)
        self._triggers: list[tuple[TriggerReceipt, SampleFrame]] = []
        self._started = 0.0
        self._first_decode: float | None = None
        self._last_decode: float | None = None
        self._first_pts: float | None = None
        self._last_pts: float | None = None
        self._decoded = 0
        self._pts_backwards = self._pts_gaps = self._pts_missing = self._decode_errors = 0
        self._max_decode_gap = 0.0
        self._cache_peak = self._cache_files = 0
        self._fault: str | None = None
        self._running = False
        self._used = False
        self._finalizer = MediaEvidenceFinalizer(spec, self._cache)
        self.process: ManagedProcess | None = None

    def poll_sample(self, timeout: float = 0) -> SampleFrame | None:
        return self._samples.poll(timeout)

    def trigger(
        self, sample: SampleFrame, clip_seconds: Literal[30, 60] = 30, pre_seconds: float = 0
    ) -> TriggerReceipt:
        if (
            clip_seconds not in {30, 60}
            or not math.isfinite(pre_seconds)
            or not 0 <= pre_seconds <= clip_seconds
        ):
            raise InspectionError("INVALID_EVIDENCE_WINDOW", 422)
        with self._lock:
            if not self._running:
                raise InspectionError("MEDIA_NOT_RUNNING", 409)
            if not self._samples.matches(sample):
                raise InspectionError("INVALID_TRIGGER_FRAME", 422)
            if len(self._triggers) >= 4:
                raise InspectionError("TRIGGER_LIMIT", 409)
            origin = sample.pts_seconds
            if origin is None:
                raise InspectionError("TRIGGER_PTS_UNAVAILABLE", 409)
            receipt = TriggerReceipt(
                trigger_id=uuid4().hex,
                sample_index=sample.index,
                frame_sha256=sample.sha256,
                clip_seconds=clip_seconds,
                requested_start=origin - pre_seconds,
                requested_end=origin - pre_seconds + clip_seconds,
            )
            self._triggers.append((receipt, sample))
            return receipt

    def _line(self, line: bytes, process: ManagedProcess) -> None:
        frame = parse_frame(line)
        if frame is None:
            if is_decode_error(line):
                with self._lock:
                    self._decode_errors += 1
                process.record_stderr(b"DECODE_ERROR\n")
            elif not line.startswith(b"[showinfo@"):
                process.record_stderr(line + b"\n")
            return
        pts = frame.pts_seconds
        now = time.monotonic()
        with self._lock:
            if frame.sample_index is None:
                self._decoded += 1
                if self._first_decode is None:
                    self._first_decode = now
                    self._first_pts = pts
                if self._last_decode is not None:
                    self._max_decode_gap = max(self._max_decode_gap, now - self._last_decode)
                self._last_decode = now
                if pts is None:
                    self._pts_missing += 1
                elif self._last_pts is not None:
                    difference = pts - self._last_pts
                    self._pts_backwards += difference < 0
                    self._pts_gaps += difference > self.spec.pts_gap_seconds
                if pts is not None:
                    self._last_pts = pts
                if self._decoded >= self.spec.max_decoded_frames:
                    self._fault = "DECODED_FRAME_LIMIT"
            else:
                self._fault = self._samples.observe_index(frame.sample_index, pts) or self._fault

    def _read_stderr(self, stream: BinaryIO, process: ManagedProcess) -> None:
        pending = bytearray()
        discarding = False
        try:
            while chunk := stream.read(4096):
                for part in chunk.splitlines(keepends=True):
                    ends = part.endswith((b"\n", b"\r"))
                    if not discarding:
                        if len(pending) + len(part) > 4096:
                            pending.clear()
                            discarding = True
                        else:
                            pending.extend(part)
                    if ends:
                        if not discarding:
                            self._line(bytes(pending).rstrip(b"\r\n"), process)
                        pending.clear()
                        discarding = False
            if pending:
                self._line(bytes(pending), process)
        except (OSError, ValueError):
            with self._lock:
                self._fault = self._fault or "STDERR_READ_FAILED"

    def _read_frames(self, stream: BinaryIO) -> None:
        frame_bytes = self.spec.width * self.spec.height * 3
        pending = bytearray()
        index = 0
        try:
            while chunk := stream.read(min(frame_bytes - len(pending), 65536)):
                pending.extend(chunk)
                if len(pending) != frame_bytes:
                    continue
                now = time.monotonic()
                with self._lock:
                    self._fault = (
                        self._samples.add_rgb(index, pending, now - self._started) or self._fault
                    )
                index += 1
                pending.clear()
        except (OSError, ValueError):
            with self._lock:
                self._fault = self._fault or "STDOUT_READ_FAILED"

    def _cache(self) -> bool:
        total = count = 0
        for path in self.spec.output_dir.iterdir():
            if path.is_file():
                total += path.stat().st_size
                count += 1
            if count > self.spec.max_cache_files:
                break
        self._cache_peak = max(self._cache_peak, total)
        self._cache_files = max(self._cache_files, count)
        return total >= self.spec.max_cache_bytes or count >= self.spec.max_cache_files

    def run(self, stop_event: threading.Event) -> MediaReport:
        with self._lock:
            if self._used:
                raise InspectionError("MEDIA_SESSION_USED", 409)
            self._used = True
            self._running = True
            self._started = time.monotonic()
        deadline = self._started + self.spec.hard_timeout_seconds
        if self.spec.monotonic_deadline is not None:
            deadline = min(deadline, self.spec.monotonic_deadline)
        try:
            if stop_event.is_set():
                raise InspectionError("MEDIA_START_CANCELLED", 409)
            if time.monotonic() >= deadline:
                raise InspectionError("MEDIA_DEADLINE_EXPIRED", 409)
            self.spec.output_dir.mkdir(parents=True, exist_ok=True)
            if any(self.spec.output_dir.iterdir()):
                raise InspectionError("MEDIA_OUTPUT_NOT_EMPTY", 409)
            args = ffmpeg_command(self.spec)
            if stop_event.is_set() or time.monotonic() >= deadline:
                raise InspectionError("MEDIA_START_CANCELLED", 409)
            process = ManagedProcess(
                args, cwd=self.spec.output_dir, external_supervision=self.spec.external_supervision
            )
        except BaseException:
            self._running = False
            raise
        reason = "HARD_DEADLINE"
        status: Literal["COMPLETED", "STOPPED", "FAILED", "LIMIT_REACHED"] = "FAILED"
        self.process = process
        readers: list[threading.Thread] = []
        try:
            process.mark_stage("CONNECTING")
            readers = [
                threading.Thread(target=self._read_frames, args=(process.stdout,), daemon=True),
                threading.Thread(
                    target=self._read_stderr, args=(process.stderr, process), daemon=True
                ),
            ]
            for thread in readers:
                thread.start()
            while True:
                now = time.monotonic()
                with self._lock:
                    first, last, fault = self._first_decode, self._last_decode, self._fault
                    evidence_end = max(
                        (
                            frame.elapsed_seconds
                            + receipt.clip_seconds
                            - max(0, (frame.pts_seconds or 0) - receipt.requested_start)
                            for receipt, frame in self._triggers
                        ),
                        default=0,
                    )
                if stop_event.is_set():
                    status, reason = "STOPPED", "STOP_REQUESTED"
                    break
                if now >= deadline:
                    reason = "HARD_DEADLINE"
                    break
                if fault:
                    reason = fault
                    status = "LIMIT_REACHED" if fault.endswith("LIMIT") else "FAILED"
                    break
                if self._cache():
                    status, reason = "LIMIT_REACHED", "CACHE_LIMIT"
                    break
                if first is None and now - self._started >= self.spec.startup_timeout_seconds:
                    reason = "FIRST_FRAME_TIMEOUT"
                    break
                if last is not None and now - last >= self.spec.silence_timeout_seconds:
                    reason = "DECODE_PATH_STALLED"
                    break
                if first is not None:
                    process.mark_stage("OBSERVING")
                    if now >= max(
                        first + self.spec.observation_seconds, self._started + evidence_end
                    ):
                        status, reason = "COMPLETED", "OBSERVATION_COMPLETE"
                        break
                if process.poll() is not None:
                    reason = "SOURCE_ENDED" if process.poll() == 0 else "DECODER_EXIT"
                    break
                stop_event.wait(0.02)
        except OSError:
            status, reason = "FAILED", "MEDIA_IO_ERROR"
        finally:
            execution_end = time.monotonic()
            with self._lock:
                self._running = False
            try:
                if process.poll() is None:
                    try:
                        process.stdin.write(b"q\n")
                        process.stdin.flush()
                        process.wait(self.spec.grace_seconds)
                    except (OSError, ValueError, TimeoutError):
                        pass
                exited = process.stop(grace_seconds=0, kill_seconds=self.spec.kill_seconds)
                joined = join_readers(readers, self.spec.reader_join_seconds)
                if not joined:
                    reason = "PIPE_CLEANUP_UNCONFIRMED"
                    status = "FAILED"
                exited = ProcessExit(
                    exited.returncode,
                    exited.signal,
                    exited.stage,
                    process.stderr_tail,
                    exited.cleanup_confirmed and joined,
                )
            finally:
                process.close()
        cleanup_end = time.monotonic()
        if not exited.cleanup_confirmed:
            status, reason = "FAILED", "CLEANUP_UNCONFIRMED"
        evidence: list[EvidenceRecord] = []
        try:
            self._cache()
            if self._triggers:
                evidence = self._finalizer.finalize(
                    self._triggers, deadline, stop_event, allow_processes=status == "COMPLETED"
                )
            self._cache()
        except OSError:
            status, reason = "FAILED", "EVIDENCE_IO_ERROR"
        evidence_end = time.monotonic()
        reasons = [reason]
        if self._samples.dropped:
            reasons.append("LOCAL_SAMPLE_OVERLOAD")
        if self._pts_backwards or self._pts_gaps:
            reasons.append("DECODE_PATH_PTS_DISCONTINUITY")
        if self._decode_errors:
            reasons.append("DECODE_ERRORS")
        if self._samples.sampled == 0:
            reasons.append("SAMPLE_EVIDENCE_INSUFFICIENT")
        confirmed = exited.cleanup_confirmed and self._finalizer.cleanup_confirmed
        if not confirmed:
            reasons.append("CLEANUP_UNCONFIRMED")
            status = "FAILED"
        return MediaReport(
            run_id=self.spec.run_id,
            trace_id=self.spec.trace_id,
            source_label=self.spec.source_label,
            status=status,
            reason_codes=reasons,
            decoded_frames=self._decoded,
            sampled_frames=self._samples.sampled,
            dropped_samples=self._samples.dropped,
            queue_high_water=self._samples.queue_high,
            pts_backward_count=self._pts_backwards,
            pts_gap_count=self._pts_gaps,
            pts_missing_count=self._pts_missing,
            first_pts_seconds=self._first_pts,
            last_pts_seconds=self._last_pts,
            max_decoded_gap_seconds=self._max_decode_gap,
            decode_error_count=self._decode_errors,
            evidence=evidence,
            cache_peak_bytes=self._cache_peak,
            cache_overshoot_bytes=max(0, self._cache_peak - self.spec.max_cache_bytes),
            cache_peak_files=self._cache_files,
            execution_elapsed_seconds=execution_end - self._started,
            cleanup_elapsed_seconds=evidence_end - execution_end,
            evidence_elapsed_seconds=evidence_end - cleanup_end,
            elapsed_seconds=time.monotonic() - self._started,
            cleanup_confirmed=confirmed,
            process_exit=ProcessSummary(**asdict(exited)),
        )
