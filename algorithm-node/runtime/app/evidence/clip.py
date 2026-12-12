"""Encode a bounded, silent H.264 clip using the existing PyAV dependency."""

from __future__ import annotations

from collections.abc import Buffer
from dataclasses import dataclass
from datetime import datetime, timedelta
from fractions import Fraction
from io import BytesIO
from time import monotonic

import av
from PIL import Image

MAX_CLIP_BYTES = 32 * 1024 * 1024
SAMPLE_RATE = 5
STEP = timedelta(seconds=1 / SAMPLE_RATE)


def encoder_available() -> bool:
    try:
        av.Codec("libx264", "w")
        return True
    except (ValueError, RuntimeError):
        return False


@dataclass(frozen=True, slots=True)
class Sample:
    at: datetime
    jpeg: bytes


class _BoundedOutput(BytesIO):
    def write(self, data: Buffer, /) -> int:
        if self.tell() + memoryview(data).nbytes > MAX_CLIP_BYTES:
            raise OverflowError("alarm clip exceeds size cap")
        return super().write(data)


def encode_clip(samples: list[Sample], start: datetime, duration_ms: int) -> bytes:
    """Use capture timestamps. A slow source must not play back at a faster speed."""
    deadline = monotonic() + 15
    buffer = _BoundedOutput()
    with av.open(buffer, mode="w", format="mp4") as container:
        stream = container.add_stream("libx264", rate=SAMPLE_RATE)
        stream.pix_fmt = "yuv420p"
        stream.options = {"preset": "veryfast", "crf": "26", "tune": "zerolatency"}
        stream.thread_count = 1
        stream.codec_context.time_base = Fraction(1, 1000)
        # MP4 otherwise assumes a fixed 200 ms for the last packet, even on a 1 FPS source.
        pts = [0, *(int((s.at - start).total_seconds() * 1000) for s in samples[1:])]
        durations = {p: q - p for p, q in zip(pts, [*pts[1:], duration_ms], strict=True)}
        if min(durations.values()) < 1:
            raise ValueError("invalid recording timestamps")

        def mux(packet: av.Packet) -> None:
            if packet.pts is None:
                raise ValueError("video packet missing presentation timestamp")
            packet.duration = durations[packet.pts]
            container.mux(packet)

        for index, sample in enumerate(samples):
            if monotonic() > deadline:
                raise TimeoutError("alarm clip encoding timed out")
            with Image.open(BytesIO(sample.jpeg)) as image:
                if index == 0:
                    stream.width = image.width - image.width % 2
                    stream.height = image.height - image.height % 2
                frame = av.VideoFrame.from_image(image)  # type: ignore[no-untyped-call]
            frame.time_base = Fraction(1, 1000)
            frame.pts = pts[index]
            for packet in stream.encode(frame):
                mux(packet)
        for packet in stream.encode():
            mux(packet)
    return buffer.getvalue()
