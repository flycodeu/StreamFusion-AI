from __future__ import annotations

import numpy as np
import pytest

from app.inference.postprocessing.yolo import bbox_iou, decode_yolo_output
from app.inference.preprocessing.letterbox import letterbox_rgb, prepare_rgb
from app.inference.types import BoundingBox


def test_letterbox_1280x720_to_640x640_exact_roundtrip_and_960() -> None:
    frame = np.zeros((720, 1280, 3), dtype=np.uint8)
    prepared, transform = letterbox_rgb(frame, 640, 640)
    assert prepared.shape == (640, 640, 3)
    assert transform.scale == pytest.approx(0.5)
    assert transform.pad_x == pytest.approx(0.0)
    assert transform.pad_y == pytest.approx(140.0)
    # ALGO-DEV-01 P4-01 example: original (200, 60) -> resized/padded (100, 170)
    fx, fy = transform.forward_point(200.0, 60.0)
    assert (fx, fy) == (pytest.approx(100.0), pytest.approx(170.0))
    recovered = transform.invert_box(100.0, 170.0, 300.0, 470.0)
    assert recovered == BoundingBox(x1=200.0, y1=60.0, x2=600.0, y2=660.0)

    # Also validate 960x960 target geometry used by human_safety_multitask_v4_960.onnx.
    prep960, tr960 = letterbox_rgb(frame, 960, 960)
    assert prep960.shape == (960, 960, 3)
    assert tr960.scale == pytest.approx(0.75)
    assert tr960.pad_y == pytest.approx(210.0)

    # Non-letterbox stretch transform imports cleanly and inverts non-square aspect ratios.
    stretched, stretch_tr = prepare_rgb(frame, 640, 640, letterbox=False)
    assert stretched.shape == (640, 640, 3)
    sfx, sfy = stretch_tr.forward_point(640.0, 360.0)
    assert (sfx, sfy) == (pytest.approx(320.0), pytest.approx(320.0))
    assert stretch_tr.invert_box(160.0, 160.0, 320.0, 320.0) == BoundingBox(
        x1=320.0, y1=180.0, x2=640.0, y2=360.0
    )


def test_bbox_iou_and_yolo_decode_and_nms() -> None:
    box = BoundingBox(0.0, 0.0, 10.0, 10.0)
    assert bbox_iou(box, box) == pytest.approx(1.0)
    assert bbox_iou(box, BoundingBox(20.0, 20.0, 30.0, 30.0)) == pytest.approx(0.0)
    assert bbox_iou(BoundingBox(0.0, 0.0, 0.0, 0.0), BoundingBox(0.0, 0.0, 0.0, 0.0)) == 0.0
    # 10x10 overlap by 5px horizontally -> inter=50, union=150 -> 1/3.
    assert bbox_iou(box, BoundingBox(5.0, 0.0, 15.0, 10.0)) == pytest.approx(1.0 / 3.0)

    frame = np.zeros((720, 1280, 3), dtype=np.uint8)
    _, transform = letterbox_rgb(frame, 960, 960)

    # Build synthetic (1, 4+8, 3) YOLOv8 output: 2 overlapping person boxes + 1 helmet box.
    raw = np.zeros((1, 12, 3), dtype=np.float32)
    # Candidate 0: person (class 5) high conf at (300, 400, 120, 240)
    raw[0, :4, 0] = [300.0, 400.0, 120.0, 240.0]
    raw[0, 4 + 5, 0] = 0.92
    # Candidate 1: overlapping person (class 5) lower conf -> suppressed by NMS
    raw[0, :4, 1] = [304.0, 402.0, 118.0, 238.0]
    raw[0, 4 + 5, 1] = 0.70
    # Candidate 2: helmet (class 4)
    raw[0, :4, 2] = [300.0, 300.0, 50.0, 40.0]
    raw[0, 4 + 4, 2] = 0.88

    labels = {4: "helmet", 5: "person"}
    dets = decode_yolo_output(
        raw,
        transform=transform,
        labels=labels,
        conf_threshold=0.5,
        iou_threshold=0.45,
        model_code="human_safety_multitask_v4",
        model_sha256="a" * 64,
    )
    assert len(dets) == 2
    assert {d.label for d in dets} == {"person", "helmet"}
    person_det = next(d for d in dets if d.label == "person")
    assert person_det.confidence == pytest.approx(0.92, abs=1e-4)
    assert person_det.model_code == "human_safety_multitask_v4"
