"""Invertible image resizing transforms for object detection pre/post-processing."""

from __future__ import annotations

from dataclasses import dataclass
from typing import Protocol

import numpy as np
from numpy.typing import NDArray
from PIL import Image

from app.inference.types import BoundingBox


class FrameTransform(Protocol):
    @property
    def src_width(self) -> int: ...

    @property
    def src_height(self) -> int: ...

    @property
    def dst_width(self) -> int: ...

    @property
    def dst_height(self) -> int: ...

    def forward_point(self, x: float, y: float) -> tuple[float, float]: ...

    def invert_point(self, x: float, y: float) -> tuple[float, float]: ...

    def invert_box(self, x1: float, y1: float, x2: float, y2: float) -> BoundingBox: ...


@dataclass(frozen=True)
class LetterboxTransform:
    scale: float
    pad_x: float
    pad_y: float
    src_width: int
    src_height: int
    dst_width: int
    dst_height: int

    def forward_point(self, x: float, y: float) -> tuple[float, float]:
        return (x * self.scale + self.pad_x, y * self.scale + self.pad_y)

    def invert_point(self, x: float, y: float) -> tuple[float, float]:
        ox = max(0.0, min(float(self.src_width), (x - self.pad_x) / self.scale))
        oy = max(0.0, min(float(self.src_height), (y - self.pad_y) / self.scale))
        return (ox, oy)

    def invert_box(self, x1: float, y1: float, x2: float, y2: float) -> BoundingBox:
        ox1, oy1 = self.invert_point(x1, y1)
        ox2, oy2 = self.invert_point(x2, y2)
        return BoundingBox(
            x1=min(ox1, ox2),
            y1=min(oy1, oy2),
            x2=max(ox1, ox2),
            y2=max(oy1, oy2),
        )


@dataclass(frozen=True)
class StretchTransform:
    scale_x: float
    scale_y: float
    src_width: int
    src_height: int
    dst_width: int
    dst_height: int

    def forward_point(self, x: float, y: float) -> tuple[float, float]:
        return (x * self.scale_x, y * self.scale_y)

    def invert_point(self, x: float, y: float) -> tuple[float, float]:
        ox = max(0.0, min(float(self.src_width), x / self.scale_x))
        oy = max(0.0, min(float(self.src_height), y / self.scale_y))
        return (ox, oy)

    def invert_box(self, x1: float, y1: float, x2: float, y2: float) -> BoundingBox:
        ox1, oy1 = self.invert_point(x1, y1)
        ox2, oy2 = self.invert_point(x2, y2)
        return BoundingBox(
            x1=min(ox1, ox2),
            y1=min(oy1, oy2),
            x2=max(ox1, ox2),
            y2=max(oy1, oy2),
        )


def letterbox_rgb(
    image_rgb: NDArray[np.uint8],
    dst_width: int,
    dst_height: int,
    *,
    fill_value: int = 114,
) -> tuple[NDArray[np.uint8], LetterboxTransform]:
    if image_rgb.ndim != 3 or image_rgb.shape[2] != 3:
        raise ValueError("expected HxWx3 RGB array")
    src_height, src_width = int(image_rgb.shape[0]), int(image_rgb.shape[1])
    if src_width <= 0 or src_height <= 0 or dst_width <= 0 or dst_height <= 0:
        raise ValueError("image dimensions must be positive")

    scale = min(dst_width / src_width, dst_height / src_height)
    new_w = max(1, int(round(src_width * scale)))
    new_h = max(1, int(round(src_height * scale)))
    left = (dst_width - new_w) // 2
    top = (dst_height - new_h) // 2

    canvas: NDArray[np.uint8] = np.full(
        (dst_height, dst_width, 3), fill_value, dtype=np.uint8
    )
    if new_w == src_width and new_h == src_height:
        resized = image_rgb
    else:
        pil_img = Image.fromarray(image_rgb, mode="RGB")
        resized_img = pil_img.resize((new_w, new_h), resample=Image.Resampling.BILINEAR)
        resized = np.asarray(resized_img, dtype=np.uint8)
    canvas[top : top + new_h, left : left + new_w] = resized

    transform = LetterboxTransform(
        scale=scale,
        pad_x=float(left),
        pad_y=float(top),
        src_width=src_width,
        src_height=src_height,
        dst_width=dst_width,
        dst_height=dst_height,
    )
    return canvas, transform


def stretch_rgb(
    image_rgb: NDArray[np.uint8],
    dst_width: int,
    dst_height: int,
) -> tuple[NDArray[np.uint8], StretchTransform]:
    """Direct aspect-stretching resize with invertible transform when letterbox=False."""
    if image_rgb.ndim != 3 or image_rgb.shape[2] != 3:
        raise ValueError("expected HxWx3 RGB array")
    src_height, src_width = int(image_rgb.shape[0]), int(image_rgb.shape[1])
    if src_width <= 0 or src_height <= 0 or dst_width <= 0 or dst_height <= 0:
        raise ValueError("image dimensions must be positive")
    pil_img = Image.fromarray(image_rgb, mode="RGB")
    resized_img = pil_img.resize((dst_width, dst_height), resample=Image.Resampling.BILINEAR)
    prepared = np.asarray(resized_img, dtype=np.uint8)
    return prepared, StretchTransform(
        scale_x=dst_width / src_width,
        scale_y=dst_height / src_height,
        src_width=src_width,
        src_height=src_height,
        dst_width=dst_width,
        dst_height=dst_height,
    )


def prepare_rgb(
    image_rgb: NDArray[np.uint8],
    dst_width: int,
    dst_height: int,
    *,
    letterbox: bool = True,
) -> tuple[NDArray[np.uint8], FrameTransform]:
    if letterbox:
        return letterbox_rgb(image_rgb, dst_width, dst_height)
    return stretch_rgb(image_rgb, dst_width, dst_height)
