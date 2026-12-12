from __future__ import annotations

from dataclasses import replace

import pytest

from app.inference.types import BoundingBox, Detection, InferenceResult
from app.scenes.base import EvaluationContext, SceneOutput
from app.scenes.plugins.fire_smoke.plugin import FireSmokePlugin
from app.scenes.registry import (
    create_scene_plugin,
    supported_scenario_codes,
    tracked_labels_for_scenario,
)


def _fire_result(
    dets: tuple[Detection, ...],
    *,
    status: str = "OK",
) -> InferenceResult:
    return InferenceResult(
        status=status,  # type: ignore[arg-type]
        model_code="fire_smoke_detect_v3",
        model_sha256="b" * 64,
        backend="onnxruntime",
        provider="CPUExecutionProvider",
        frame_index=1,
        latency_ms=8.0,
        detections=dets,
    )


def _ctx(
    result: InferenceResult,
    *,
    scenario_code: str = "fire_detect",
    regions: list[dict[str, object]] | None = None,
    params: dict[str, object] | None = None,
) -> EvaluationContext:
    return EvaluationContext(
        binding_id="b-fire",
        scenario_code=scenario_code,
        source_session_id="s-1",
        frame_index=1,
        pts_sec=0.5,
        frame_width=1280,
        frame_height=720,
        inference=result,
        track_ids={},
        params=params or {"confidence": 0.45},
        hit_rule="BOTTOM_CENTER",
        overlap_fraction=None,
        regions=regions if regions is not None else [],
    )


def test_fire_detect_and_smoke_detect_and_combined_variants() -> None:
    dets = (
        Detection(
            0, "fire", 0.88, BoundingBox(200, 120, 340, 260), "fire_smoke_detect_v3", "b" * 64
        ),
        Detection(
            1, "smoke", 0.81, BoundingBox(600, 80, 760, 240), "fire_smoke_detect_v3", "b" * 64
        ),
    )
    res = _fire_result(dets)

    fire_j = FireSmokePlugin("fire_detect", expected_model_code="fire_smoke_detect_v3").evaluate(
        _ctx(res, scenario_code="fire_detect")
    )
    assert len(fire_j) == 1
    assert fire_j[0].subject_key == "label:fire"
    assert fire_j[0].verdict == "VIOLATION"
    assert fire_j[0].reason_code == "FIRE_DETECTED"
    assert len(fire_j[0].overlays) == 1

    smoke_j = FireSmokePlugin("smoke_detect", expected_model_code="fire_smoke_detect_v3").evaluate(
        _ctx(res, scenario_code="smoke_detect")
    )
    assert len(smoke_j) == 1
    assert smoke_j[0].subject_key == "label:smoke"
    assert smoke_j[0].verdict == "VIOLATION"
    assert smoke_j[0].reason_code == "SMOKE_DETECTED"

    both_j = FireSmokePlugin("fire_smoke", expected_model_code="fire_smoke_detect_v3").evaluate(
        _ctx(res, scenario_code="fire_smoke")
    )
    assert {j.subject_key: j.verdict for j in both_j} == {
        "label:fire": "VIOLATION",
        "label:smoke": "VIOLATION",
    }


def test_fire_roi_empty_full_frame_and_exclude_override() -> None:
    det = Detection(
        0, "fire", 0.91, BoundingBox(580, 300, 680, 420), "fire_smoke_detect_v3", "b" * 64
    )
    res = _fire_result((det,))
    plugin = FireSmokePlugin("fire_detect", expected_model_code="fire_smoke_detect_v3")

    # Empty binding.regions means full frame.
    assert plugin.evaluate(_ctx(res, regions=[]))[0].verdict == "VIOLATION"

    # EXCLUDE overrides INCLUDE for matching BOTTOM_CENTER (0.492, 0.583).
    regions = [
        {
            "type": "INCLUDE",
            "points": [
                {"x": 0.4, "y": 0.3},
                {"x": 0.7, "y": 0.3},
                {"x": 0.7, "y": 0.8},
                {"x": 0.4, "y": 0.8},
            ],
        },
        {
            "type": "EXCLUDE",
            "points": [
                {"x": 0.45, "y": 0.5},
                {"x": 0.52, "y": 0.5},
                {"x": 0.52, "y": 0.65},
                {"x": 0.45, "y": 0.65},
            ],
        },
    ]
    excluded = plugin.evaluate(_ctx(res, regions=regions))
    assert excluded[0].verdict == "COMPLIANT"
    assert excluded[0].reason_code == "CLEAR"


def test_fire_too_small_and_inference_error_return_undetermined() -> None:
    tiny = Detection(
        0, "fire", 0.85, BoundingBox(100, 100, 110, 108), "fire_smoke_detect_v3", "b" * 64
    )
    plugin = FireSmokePlugin("fire_detect", expected_model_code="fire_smoke_detect_v3")
    small_j = plugin.evaluate(_ctx(_fire_result((tiny,))))
    assert small_j[0].verdict == "UNDETERMINED"
    assert small_j[0].reason_code == "TOO_SMALL"

    err_j = plugin.evaluate(_ctx(_fire_result((), status="TIMEOUT")))
    assert err_j[0].verdict == "UNDETERMINED"
    assert err_j[0].subject_key == "binding:b-fire"
    assert err_j[0].reason_code == "INFERENCE_TIMEOUT"


def test_scene_registry_dispatch() -> None:
    codes = supported_scenario_codes()
    assert {"helmet_missing", "fire_detect", "smoke_detect", "fire_smoke"} <= codes
    assert "fire" in tracked_labels_for_scenario("fire_detect")
    assert "smoke" in tracked_labels_for_scenario("fire_smoke")
    plugin = create_scene_plugin(
        "fire_detect",
        expected_model_code="fire_smoke_detect_v3",
    )
    assert plugin.scenario_code == "fire_detect"
    with pytest.raises(ValueError, match="unsupported scenarioCode"):
        create_scene_plugin("unknown_scene", expected_model_code="m")


def test_vehicle_plugin_returns_a_tracked_recognition_result() -> None:
    box = BoundingBox(20, 30, 140, 160)
    result = _fire_result(
        (
            Detection(2, "car", 0.94, box, "vehicle-model", "c" * 64),
            Detection(0, "person", 0.98, box, "vehicle-model", "c" * 64),
        )
    )
    ctx = replace(_ctx(result, scenario_code="vehicle_recognition"), track_ids={0: 21})
    plugin = create_scene_plugin("vehicle_recognition", expected_model_code="vehicle-model")
    [car] = plugin.evaluate(ctx)
    assert car.verdict == "RECOGNIZED"
    assert car.subject_key == "vehicle:21" and car.identity_stable
    assert car.output is not None and car.output.data == {"vehicleType": "car"}
    assert car.overlays[0].bbox == box


def test_revalidate_mutable_plugin_data_before_handover() -> None:
    output = SceneOutput(data={"marks": ["000731"]})
    output.data["marks"] = list(range(65))
    with pytest.raises(ValueError, match="64 items"):
        output.to_wire()
    output.data.clear()
    with pytest.raises(ValueError, match="empty"):
        output.to_wire()
