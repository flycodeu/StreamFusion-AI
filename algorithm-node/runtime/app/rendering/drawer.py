"""Independent frame overlay rendering and JPEG encoding via Pillow."""

from __future__ import annotations

import io
from collections.abc import Sequence
from functools import lru_cache
from pathlib import Path
from typing import Any

import numpy as np
from numpy.typing import NDArray
from PIL import Image, ImageDraw, ImageFont

from app.inference.types import DrawPrimitive

_FONT_CANDIDATES = (
    "C:/Windows/Fonts/msyh.ttc",
    "C:/Windows/Fonts/simhei.ttf",
    "/usr/share/fonts/truetype/noto/NotoSansCJK-Regular.ttc",
    "/usr/share/fonts/opentype/noto/NotoSansCJK-Regular.ttc",
    "/usr/share/fonts/truetype/dejavu/DejaVuSans.ttf",
)


@lru_cache(maxsize=4)
def _load_font(size: int) -> Any:
    for candidate in _FONT_CANDIDATES:
        path = Path(candidate)
        if path.is_file():
            try:
                return ImageFont.truetype(str(path), size=size)
            except OSError:
                continue
    return ImageFont.load_default()


def render_annotated_rgb(
    frame_rgb: NDArray[np.uint8],
    primitives: Sequence[DrawPrimitive],
    *,
    regions: Sequence[dict[str, Any]] = (),
) -> Image.Image:
    """Draw primitives and binding regions onto a copy of frame_rgb (never mutates input)."""
    image = Image.fromarray(np.array(frame_rgb, dtype=np.uint8, copy=True), mode="RGB")
    draw = ImageDraw.Draw(image)
    font = _load_font(16)
    fw, fh = image.size

    for region in regions:
        if not isinstance(region, dict):
            continue
        raw_pts = region.get("points")
        if not isinstance(raw_pts, list) or len(raw_pts) < 3:
            continue
        poly = [
            (float(pt["x"]) * fw, float(pt["y"]) * fh)
            for pt in raw_pts
            if isinstance(pt, dict) and "x" in pt and "y" in pt
        ]
        if len(poly) >= 3:
            kind = str(region.get("type") or "INCLUDE").upper()
            color = (16, 185, 129) if kind == "INCLUDE" else (156, 163, 175)
            draw.polygon(poly, outline=color, width=2)

    for item in primitives:
        if item.kind == "bbox" and item.bbox is not None:
            coords = [item.bbox.x1, item.bbox.y1, item.bbox.x2, item.bbox.y2]
            draw.rectangle(coords, outline=item.color_rgb, width=max(1, item.line_width))
            if item.label:
                text_pos = (max(2.0, item.bbox.x1), max(2.0, item.bbox.y1 - 20.0))
                tb = draw.textbbox(text_pos, item.label, font=font)
                draw.rectangle(tb, fill=item.color_rgb)
                draw.text(text_pos, item.label, fill=(255, 255, 255), font=font)
        elif item.kind == "polygon" and len(item.polygon) >= 3:
            draw.polygon(list(item.polygon), outline=item.color_rgb, width=max(1, item.line_width))

    return image


def encode_rgb_jpeg(frame_rgb: NDArray[np.uint8], *, quality: int = 88) -> bytes:
    image = Image.fromarray(frame_rgb, mode="RGB")
    buf = io.BytesIO()
    image.save(buf, format="JPEG", quality=quality)
    return buf.getvalue()


def encode_annotated_jpeg(
    frame_rgb: NDArray[np.uint8],
    primitives: Sequence[DrawPrimitive],
    *,
    regions: Sequence[dict[str, Any]] = (),
    quality: int = 88,
) -> bytes:
    image = render_annotated_rgb(frame_rgb, primitives, regions=regions)
    buf = io.BytesIO()
    image.save(buf, format="JPEG", quality=quality)
    return buf.getvalue()
