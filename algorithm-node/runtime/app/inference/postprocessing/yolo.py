"""Vectorized YOLO output tensor decoding and per-class NMS."""

from __future__ import annotations

from collections.abc import Mapping

import numpy as np
from numpy.typing import NDArray

from app.inference.preprocessing.letterbox import FrameTransform
from app.inference.types import BoundingBox, Detection


def bbox_iou(box_a: BoundingBox, box_b: BoundingBox) -> float:
    """Compute IoU for two axis-aligned boxes (0.0 on zero-area or disjoint boxes)."""
    # Adapted from Rebucca's rectangular IoU helper (MIT License).
    ix1 = max(box_a.x1, box_b.x1)
    iy1 = max(box_a.y1, box_b.y1)
    ix2 = min(box_a.x2, box_b.x2)
    iy2 = min(box_a.y2, box_b.y2)
    iw = max(0.0, ix2 - ix1)
    ih = max(0.0, iy2 - iy1)
    inter = iw * ih
    if inter <= 0.0:
        return 0.0
    union = box_a.area + box_b.area - inter
    return float(inter / union) if union > 0.0 else 0.0


def _nms_indices(
    boxes_xyxy: NDArray[np.float32],
    scores: NDArray[np.float32],
    iou_threshold: float,
    max_det: int,
) -> list[int]:
    if boxes_xyxy.shape[0] == 0:
        return []
    x1 = boxes_xyxy[:, 0]
    y1 = boxes_xyxy[:, 1]
    x2 = boxes_xyxy[:, 2]
    y2 = boxes_xyxy[:, 3]
    areas = np.maximum(0.0, x2 - x1) * np.maximum(0.0, y2 - y1)
    order = scores.argsort()[::-1]
    keep: list[int] = []
    while order.size > 0 and len(keep) < max_det:
        i = int(order[0])
        keep.append(i)
        if order.size == 1:
            break
        rest = order[1:]
        xx1 = np.maximum(x1[i], x1[rest])
        yy1 = np.maximum(y1[i], y1[rest])
        xx2 = np.minimum(x2[i], x2[rest])
        yy2 = np.minimum(y2[i], y2[rest])
        w = np.maximum(0.0, xx2 - xx1)
        h = np.maximum(0.0, yy2 - yy1)
        inter = w * h
        union = areas[i] + areas[rest] - inter
        ious = np.where(union > 0.0, inter / union, 0.0)
        order = rest[ious <= iou_threshold]
    return keep


def _looks_like_nms_free(arr: NDArray[np.float32]) -> bool:
    if arr.shape[1] != 6 or arr.shape[0] == 0:
        return False
    finite_mask = np.all(np.isfinite(arr), axis=1)
    if not np.any(finite_mask):
        return False
    valid = arr[finite_mask]
    # NMS-free outputs always carry non-negative integer class IDs in column 5,
    # whereas 2-class standard YOLO outputs carry floating-point class probabilities in [0, 1].
    col5 = valid[:, 5]
    if not bool(np.all((col5 >= 0.0) & (np.abs(col5 - np.round(col5)) < 1e-4))):
        return False
    scored = valid[valid[:, 4] > 1e-4]
    if scored.shape[0] > 0:
        if not bool(np.all((scored[:, 2] >= scored[:, 0]) & (scored[:, 3] >= scored[:, 1]))):
            return False
    return True


def decode_yolo_output(
    raw_output: NDArray[np.float32],
    *,
    transform: FrameTransform,
    labels: Mapping[int, str],
    conf_threshold: float,
    iou_threshold: float,
    model_code: str,
    model_sha256: str,
    max_det: int = 300,
) -> tuple[Detection, ...]:
    """Decode Ultralytics YOLOv8/v11 ONNX detection outputs into original-frame Detections."""
    arr = np.asarray(raw_output, dtype=np.float32)
    if arr.ndim == 3:
        if arr.shape[0] != 1:
            raise ValueError(f"expected batch=1 output, got shape {arr.shape}")
        arr = arr[0]
    if arr.ndim != 2:
        raise ValueError(f"expected 2D/3D YOLO output, got shape {arr.shape}")

    # End-to-end NMS-free layout: (N, 6) -> x1, y1, x2, y2, score, class_id
    if _looks_like_nms_free(arr):
        finite = np.all(np.isfinite(arr), axis=1)
        mask = finite & (arr[:, 4] >= conf_threshold)
        selected = arr[mask]
        if selected.shape[0] > 1:
            selected = selected[selected[:, 4].argsort()[::-1]]
        detections: list[Detection] = []
        for row in selected[:max_det]:
            cls_id = int(round(float(row[5])))
            label = labels.get(cls_id, f"class_{cls_id}")
            bbox = transform.invert_box(float(row[0]), float(row[1]), float(row[2]), float(row[3]))
            if bbox.area <= 0.0:
                continue
            detections.append(
                Detection(
                    class_id=cls_id,
                    label=label,
                    confidence=float(row[4]),
                    bbox=bbox,
                    model_code=model_code,
                    model_sha256=model_sha256,
                )
            )
        return tuple(detections)

    # Standard YOLOv8/v11 layout: (4 + num_classes, N) -> transpose to (N, 4 + C).
    # Note: when synthetic tests pass few anchors (N < 5 <= C), axis 1 < 5 identifies (C, N).
    if arr.shape[1] < 5 <= arr.shape[0]:
        pred = arr.T
    elif arr.shape[0] < 5 <= arr.shape[1]:
        pred = arr
    else:
        pred = arr.T if arr.shape[0] < arr.shape[1] else arr
    if pred.shape[1] < 5:
        raise ValueError(f"unsupported YOLO channel dimension {pred.shape[1]}")

    finite_rows = np.all(np.isfinite(pred), axis=1)
    if not np.any(finite_rows):
        return ()
    pred = pred[finite_rows]

    class_scores = pred[:, 4:]
    cls_ids = np.argmax(class_scores, axis=1)
    scores = class_scores[np.arange(pred.shape[0]), cls_ids]
    keep_mask = scores >= conf_threshold
    if not np.any(keep_mask):
        return ()

    filt_boxes = pred[keep_mask, :4]
    filt_scores = scores[keep_mask]
    filt_cls = cls_ids[keep_mask]

    cx = filt_boxes[:, 0]
    cy = filt_boxes[:, 1]
    bw = filt_boxes[:, 2]
    bh = filt_boxes[:, 3]
    xyxy = np.stack([cx - bw * 0.5, cy - bh * 0.5, cx + bw * 0.5, cy + bh * 0.5], axis=1).astype(
        np.float32
    )

    # Per-class NMS offsets coordinates by class_id * offset_step cleanly in one pass.
    max_wh = float(max(transform.dst_width, transform.dst_height, 4096))
    offsets = filt_cls.astype(np.float32)[:, None] * max_wh
    kept = _nms_indices(xyxy + offsets, filt_scores, iou_threshold=iou_threshold, max_det=max_det)

    results: list[Detection] = []
    for idx in kept:
        x1, y1, x2, y2 = (
            float(xyxy[idx, 0]),
            float(xyxy[idx, 1]),
            float(xyxy[idx, 2]),
            float(xyxy[idx, 3]),
        )
        bbox = transform.invert_box(x1, y1, x2, y2)
        if bbox.area <= 0.0:
            continue
        cls_id = int(filt_cls[idx])
        results.append(
            Detection(
                class_id=cls_id,
                label=labels.get(cls_id, f"class_{cls_id}"),
                confidence=float(filt_scores[idx]),
                bbox=bbox,
                model_code=model_code,
                model_sha256=model_sha256,
            )
        )
    return tuple(results)
