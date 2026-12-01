"""Pair raw frames with observed indices on the session's bounded sample path."""

from __future__ import annotations

import hashlib
import math
import queue
from datetime import UTC, datetime

from camera_inspector.media.model import MediaSpec, SampleFrame


class SampleBuffer:
    """The session serializes writers; the consumer polls its thread-safe queue."""

    def __init__(self, spec: MediaSpec) -> None:
        self.spec = spec
        self._queue: queue.Queue[SampleFrame] = queue.Queue(spec.queue_capacity)
        self._frames: dict[int, tuple[bytes, datetime, float]] = {}
        self._metadata: dict[int, float | None] = {}
        self._issued: dict[int, tuple[str, float | None, float, datetime]] = {}
        self._pair_floor = 0
        self._sample_sequence = -1
        self.sampled = self.dropped = self.queue_high = 0

    def poll(self, timeout: float) -> SampleFrame | None:
        if not math.isfinite(timeout) or not 0 <= timeout <= 60:
            raise ValueError("sample poll timeout must be between 0 and 60 seconds")
        try:
            return self._queue.get(timeout=timeout)
        except queue.Empty:
            return None

    def matches(self, sample: SampleFrame) -> bool:
        original = self._issued.get(sample.index)
        return not (
            sample.run_id != self.spec.run_id
            or sample.width != self.spec.width
            or sample.height != self.spec.height
            or not isinstance(sample.rgb, bytes)
            or len(sample.rgb) != self.spec.width * self.spec.height * 3
            or original
            != (sample.sha256, sample.pts_seconds, sample.elapsed_seconds, sample.received_at)
            or hashlib.sha256(sample.rgb).hexdigest() != sample.sha256
        )

    def observe_index(self, index: int, pts: float | None) -> str | None:
        if index <= self._sample_sequence:
            return "SAMPLE_METADATA_RESET"
        self._sample_sequence = index
        if index < self._pair_floor:
            return None
        self._metadata[index] = pts
        return self._pair(index)

    def add_rgb(self, index: int, rgb: bytes | bytearray, elapsed: float) -> str | None:
        if index < self._pair_floor:
            return None
        self._frames[index] = (bytes(rgb), datetime.now(UTC), elapsed)
        return self._pair(index)

    def _pair(self, index: int) -> str | None:
        if index in self._frames and index in self._metadata:
            rgb, received, elapsed = self._frames.pop(index)
            pts = self._metadata.pop(index)
            self.sampled += 1
            if self.sampled > self.spec.max_samples:
                return "SAMPLE_LIMIT"
            frame = SampleFrame(
                run_id=self.spec.run_id,
                index=index,
                pts_seconds=pts,
                received_at=received,
                elapsed_seconds=elapsed,
                width=self.spec.width,
                height=self.spec.height,
                rgb=rgb,
                sha256=hashlib.sha256(rgb).hexdigest(),
            )
            self._issued[index] = (frame.sha256, pts, elapsed, received)
            try:
                self._queue.put_nowait(frame)
            except queue.Full:
                self.dropped += 1
            self.queue_high = max(self.queue_high, self._queue.qsize())
        while len(self._frames) + len(self._metadata) > self.spec.queue_capacity + 2:
            oldest = min((*self._frames, *self._metadata))
            self._frames.pop(oldest, None)
            self._metadata.pop(oldest, None)
            self._pair_floor = oldest + 1
            self.dropped += 1
        return None
