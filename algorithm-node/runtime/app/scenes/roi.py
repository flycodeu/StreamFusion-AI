"""Binding-local ROI geometry checks (strictly per-binding, zero defaultRegions fallback)."""

from __future__ import annotations

from collections.abc import Sequence
from typing import Any

from app.inference.types import BoundingBox


def _point_in_polygon(px: float, py: float, polygon: Sequence[tuple[float, float]]) -> bool:
    inside = False
    n = len(polygon)
    if n < 3:
        return False
    j = n - 1
    for i in range(n):
        xi, yi = polygon[i]
        xj, yj = polygon[j]
        if ((yi > py) != (yj > py)) and (
            px < (xj - xi) * (py - yi) / ((yj - yi) if (yj - yi) != 0 else 1e-12) + xi
        ):
            inside = not inside
        j = i
    return inside


def _overlap_ratio_norm(
    norm_box: tuple[float, float, float, float],
    polygon: Sequence[tuple[float, float]],
    samples: int = 9,
) -> float:
    nx1, ny1, nx2, ny2 = norm_box
    if nx2 <= nx1 or ny2 <= ny1:
        return 0.0
    hits = 0
    total = samples * samples
    dx = (nx2 - nx1) / samples
    dy = (ny2 - ny1) / samples
    for iy in range(samples):
        py = ny1 + (iy + 0.5) * dy
        for ix in range(samples):
            px = nx1 + (ix + 0.5) * dx
            if _point_in_polygon(px, py, polygon):
                hits += 1
    return hits / total


def parse_region_polygons(
    regions: Sequence[dict[str, Any]],
) -> tuple[list[tuple[tuple[float, float], ...]], list[tuple[tuple[float, float], ...]]]:
    includes: list[tuple[tuple[float, float], ...]] = []
    excludes: list[tuple[tuple[float, float], ...]] = []
    for entry in regions:
        if not isinstance(entry, dict):
            continue
        raw_points = entry.get("points")
        if not isinstance(raw_points, list) or len(raw_points) < 3:
            continue
        pts: list[tuple[float, float]] = []
        for pt in raw_points:
            if isinstance(pt, dict) and "x" in pt and "y" in pt:
                pts.append((float(pt["x"]), float(pt["y"])))
        if len(pts) < 3:
            continue
        kind = str(entry.get("type") or "INCLUDE").upper()
        if kind == "EXCLUDE":
            excludes.append(tuple(pts))
        else:
            includes.append(tuple(pts))
    return includes, excludes


def box_hits_regions(
    bbox: BoundingBox,
    regions: Sequence[dict[str, Any]],
    *,
    hit_rule: str = "BOTTOM_CENTER",
    overlap_fraction: float | None = None,
    frame_width: int,
    frame_height: int,
) -> bool:
    """Evaluate binding.regions only. Empty binding.regions explicitly means full frame."""
    if not regions:
        return True
    includes, excludes = parse_region_polygons(regions)
    if not includes and not excludes:
        return True

    fw = max(1.0, float(frame_width))
    fh = max(1.0, float(frame_height))
    norm_box = (
        max(0.0, min(1.0, bbox.x1 / fw)),
        max(0.0, min(1.0, bbox.y1 / fh)),
        max(0.0, min(1.0, bbox.x2 / fw)),
        max(0.0, min(1.0, bbox.y2 / fh)),
    )
    anchor_x = (norm_box[0] + norm_box[2]) * 0.5
    anchor_y = norm_box[3] if hit_rule == "BOTTOM_CENTER" else (norm_box[1] + norm_box[3]) * 0.5
    threshold = 0.25 if overlap_fraction is None else float(overlap_fraction)

    def _matches(poly: tuple[tuple[float, float], ...]) -> bool:
        if hit_rule == "OVERLAP":
            return _overlap_ratio_norm(norm_box, poly) >= threshold
        return _point_in_polygon(anchor_x, anchor_y, poly)

    if any(_matches(poly) for poly in excludes):
        return False
    if not includes:
        return True
    return any(_matches(poly) for poly in includes)
