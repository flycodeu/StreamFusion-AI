"""Strongly typed inference, coordinate, and overlay data contracts."""

from __future__ import annotations

from dataclasses import dataclass
from typing import Literal

InferenceStatus = Literal["OK", "TIMEOUT", "LOAD_ERROR", "PARSE_ERROR"]


@dataclass(frozen=True)
class BoundingBox:
    x1: float
    y1: float
    x2: float
    y2: float

    @property
    def width(self) -> float:
        return max(0.0, self.x2 - self.x1)

    @property
    def height(self) -> float:
        return max(0.0, self.y2 - self.y1)

    @property
    def area(self) -> float:
        return self.width * self.height

    @property
    def center(self) -> tuple[float, float]:
        return ((self.x1 + self.x2) * 0.5, (self.y1 + self.y2) * 0.5)

    @property
    def bottom_center(self) -> tuple[float, float]:
        return ((self.x1 + self.x2) * 0.5, self.y2)


@dataclass(frozen=True)
class Detection:
    class_id: int
    label: str
    confidence: float
    bbox: BoundingBox
    model_code: str
    model_sha256: str


@dataclass(frozen=True)
class WarmupInfo:
    backend: str
    provider: str
    device: str
    latency_ms: float
    input_shape: tuple[int, ...]


@dataclass(frozen=True)
class InferenceResult:
    status: InferenceStatus
    model_code: str
    model_sha256: str
    backend: str
    provider: str
    frame_index: int
    latency_ms: float
    detections: tuple[Detection, ...] = ()
    error_reason: str | None = None


@dataclass(frozen=True)
class DrawPrimitive:
    kind: Literal["bbox", "polygon"]
    label: str
    color_rgb: tuple[int, int, int]
    bbox: BoundingBox | None = None
    polygon: tuple[tuple[float, float], ...] = ()
    subject_key: str | None = None
    line_width: int = 2
