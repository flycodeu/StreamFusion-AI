"""One bounded rolling buffer per authorized run. No second stream connection."""

from __future__ import annotations

import logging
from collections import deque
from collections.abc import Callable
from dataclasses import dataclass
from datetime import UTC, datetime, timedelta
from io import BytesIO
from queue import Empty, Full, Queue
from threading import Event, Lock, Thread
from typing import Any

import numpy as np
from numpy.typing import NDArray
from PIL import Image

from app.decoding.decoder import DecodedFrame
from app.events.engine import TriggeredEvent
from app.evidence.capture_worker import CaptureWorker
from app.evidence.clip import MAX_CLIP_BYTES, STEP, Sample, encode_clip

LOG = logging.getLogger(__name__)
Completion = Callable[[dict[str, Any], bytes | None], None]
_MAX_ACTIVE = 8
_RAW_QUEUE_BYTES = 32 * 1024 * 1024
_GAP = timedelta(seconds=1)


def missing_clip(code: str) -> dict[str, Any]:
    return {
        "state": "MISSING",
        "preMs": 0,
        "postMs": 0,
        "errorCode": code,
    }


@dataclass(slots=True)
class _Request:
    event: TriggeredEvent
    done: Completion

    @property
    def start(self) -> datetime:
        return self.event.observed_at_utc - timedelta(
            seconds=self.event.evidence_policy.pre_record_seconds
        )

    @property
    def end(self) -> datetime:
        return self.event.observed_at_utc + timedelta(
            seconds=self.event.evidence_policy.post_record_seconds
        )

    def finish(self, samples: deque[Sample], encoder: CaptureWorker, covered: datetime) -> None:
        event = self.event
        at = event.observed_at_utc
        start = self.start
        # Only frames taken within the requested interval may enter the actual clip.
        if not samples or samples[0].at > at or covered < at:
            self.done(missing_clip("VIDEO_GAP"), None)
            return
        left = max(start, samples[0].at)
        right = min(self.end, covered)
        pre = max(0, int((at - left).total_seconds() * 1000))
        post = max(0, int((right - at).total_seconds() * 1000))
        stop = left + timedelta(milliseconds=pre + post)
        frames = [s for s in samples if start <= s.at < stop]
        if not frames:
            self.done(missing_clip("VIDEO_GAP"), None)
            return

        def encode() -> None:
            try:
                data = encode_clip(frames, left, pre + post)
            except Exception as exc:
                LOG.warning(
                    "Clip encoding failed eventId=%s error=%s", event.event_id, type(exc).__name__
                )
                self.done(missing_clip("VIDEO_ENCODING_FAILED"), None)
                return
            info: dict[str, Any] = {
                "state": "READY",
                "preMs": pre,
                "postMs": post,
            }
            if (
                pre != event.evidence_policy.pre_record_seconds * 1000
                or post != event.evidence_policy.post_record_seconds * 1000
            ):
                info.update(state="PARTIAL", errorCode="VIDEO_GAP")
            self.done(info, data)

        if not encoder.submit(encode):
            self.done(missing_clip("VIDEO_QUEUE_FULL"), None)


@dataclass(slots=True)
class _Frame:
    segment: int
    session: str
    at: datetime
    until: datetime
    rgb: NDArray[np.uint8]


class AlarmRecorder:
    """Decoder submits sampled frames. A single consumer owns the ring and requests."""

    def __init__(self, retention_seconds: int) -> None:
        self._retention = timedelta(seconds=retention_seconds + 2)
        self._jobs: Queue[_Frame | _Request | datetime] = Queue(maxsize=8)
        self._encoder = CaptureWorker(max_pending=2)
        self._samples: deque[Sample] = deque()
        self._bytes = 0
        self._active: list[_Request] = []
        self._stopped = Event()
        self._delivery_lock = Lock()
        self._closed = False
        self._post_until: datetime | None = None
        self._until: datetime | None = None
        self._session = ""
        self._segment = 0
        self._current = 0
        self._last_end: datetime | None = None
        self._next: datetime | None = None
        self._thread = Thread(target=self._run, name="alarm-buffer", daemon=True)
        self._thread.start()

    def feed(
        self,
        frame: DecodedFrame,
        grant: tuple[datetime, datetime] | None,
        *,
        quota_reached: bool = False,
    ) -> None:
        at = frame.captured_at_utc
        if quota_reached and grant:
            # A closed grant cannot be resumed by a later shift or after a shutdown.
            continuous = self._last_end is not None and grant[0] < self._last_end
            end = self._post_until if continuous else None
            grant = (grant[0], min(grant[1], end)) if end else None
        if grant is None or not grant[0] <= at < grant[1]:
            if self._last_end is not None:
                cutoff = min(at, self._last_end, grant[1] if grant else at)
                try:
                    self._jobs.put_nowait(cutoff)
                except Full:
                    return  # Retry the boundary without admitting another frame.
            self._last_end = None
            return
        if self._last_end is None or grant[0] >= self._last_end:
            self._segment += 1
            self._next = None
        self._last_end = grant[1]
        if self._next is not None and at < self._next:
            return
        self._next = (at if self._next is None or at - self._next >= STEP else self._next) + STEP
        # Limit queued RGB frames by source resolution. Keep a slot for a single large frame.
        slots = max(1, _RAW_QUEUE_BYTES // max(1, frame.width * frame.height * 3))
        if self._jobs.qsize() >= slots:
            return
        try:
            self._jobs.put_nowait(
                _Frame(self._segment, frame.source_session_id, at, grant[1], frame.rgb())
            )
        except Full:
            pass  # The next accepted timestamp exposes gaps. Never block the decoder.

    def request(self, event: TriggeredEvent, done: Completion) -> None:
        def deliver(info: dict[str, Any], data: bytes | None) -> None:
            # Recovery owns the manifest once close returns, including on encoder timeout.
            with self._delivery_lock:
                if not self._closed:
                    done(info, data)

        request = _Request(event, deliver)
        try:
            self._jobs.put_nowait(request)
            self._post_until = max(self._post_until or request.end, request.end)
        except Full:
            deliver(missing_clip("VIDEO_QUEUE_FULL"), None)

    def _finish_due(self, now: datetime, *, flush: bool = False) -> None:
        waiting = []
        for request in self._active:
            if flush or request.end <= now:
                last = self._samples[-1].at
                covered = now if flush and last <= now <= last + _GAP else last
                request.finish(self._samples, self._encoder, covered)
            else:
                waiting.append(request)
        self._active = waiting

    def _end_segment(self, at: datetime) -> None:
        self._finish_due(min(at, self._until or at), flush=True)
        self._samples.clear()
        self._bytes = 0
        self._until = None

    def _append(self, frame: _Frame) -> None:
        if (
            frame.segment != self._current
            or frame.session != self._session
            or self._samples
            and frame.at - self._samples[-1].at > _GAP
        ):
            self._end_segment(frame.at)
            self._current, self._session = frame.segment, frame.session
        self._until = frame.until
        image = Image.fromarray(frame.rgb)
        image.thumbnail((640, 640))
        output = BytesIO()
        image.save(output, format="JPEG", quality=80)
        sample = Sample(frame.at, output.getvalue())
        self._samples.append(sample)
        self._bytes += len(sample.jpeg)
        self._trim(frame.at)
        self._finish_due(frame.at)

    def _trim(self, now: datetime) -> None:
        # Keep only pre-roll outside alarms. Do not evict an active alarm's trigger:
        # finish a shorter clip before the memory cap would turn it into a gap.
        retain_from = now - self._retention
        for request in self._active:
            retain_from = min(retain_from, request.start, request.event.observed_at_utc - _GAP)
        while len(self._samples) > 1 and (
            self._bytes > MAX_CLIP_BYTES or self._samples[0].at < retain_from
        ):
            if self._bytes > MAX_CLIP_BYTES:
                for request in self._active.copy():
                    if self._samples[1].at > request.event.observed_at_utc:
                        self._active.remove(request)
                        request.finish(self._samples, self._encoder, now)
            self._bytes -= len(self._samples.popleft().jpeg)

    def _run(self) -> None:
        while not self._stopped.is_set() or not self._jobs.empty():
            try:
                item = self._jobs.get(timeout=0.2)
            except Empty:
                now = datetime.now(UTC)
                if self._until and now >= self._until:
                    self._end_segment(self._until)
                else:
                    self._finish_due(now - _GAP)
                continue
            try:
                if isinstance(item, _Frame):
                    self._append(item)
                elif isinstance(item, datetime):
                    self._end_segment(item)
                elif item.event.source_session_id != self._session or not self._samples:
                    item.done(missing_clip("VIDEO_GAP"), None)
                elif len(self._active) >= _MAX_ACTIVE:
                    item.done(missing_clip("VIDEO_QUEUE_FULL"), None)
                else:
                    self._active.append(item)
                    self._finish_due(self._samples[-1].at)
            except Exception:
                LOG.exception("Alarm buffer operation failed")
            finally:
                del item
        self._end_segment(datetime.now(UTC))

    def close(self) -> None:
        self._stopped.set()
        self._thread.join(timeout=3)
        self._encoder.close()
        with self._delivery_lock:
            self._closed = True
