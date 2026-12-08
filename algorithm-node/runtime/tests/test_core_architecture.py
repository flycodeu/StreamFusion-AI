from __future__ import annotations

from uuid import uuid4

from fastapi.testclient import TestClient

from app.core.enums import PreviewMode, RuntimeErrorCode
from app.main import create_app
from app.settings import Settings
from app.worker.spec_models import parse_task_spec


def test_scene_descriptor_validates_plugin_params_without_global_leaks() -> None:
    import pytest
    from pydantic import ValidationError

    from app.scenes.registry import get_descriptor, validate_scenario_params

    fire_desc = get_descriptor("fire_detect")
    assert fire_desc is not None and fire_desc.display_name == "火焰检测"
    validated = validate_scenario_params("fire_detect", {"confidence": 0.7, "minBoxPx": 24})
    assert validated["minBoxPx"] == 24
    with pytest.raises(ValidationError):
        validate_scenario_params("fire_detect", {"minBoxPx": 2})


def test_iou_tracker_maintains_bounded_track_history_snapshots() -> None:
    from app.inference.types import BoundingBox, Detection
    from app.tracking.iou_tracker import IoUTracker

    tracker = IoUTracker(max_missed=1)
    for step in range(40):
        det = Detection(
            class_id=0,
            label="person",
            confidence=0.9,
            bbox=BoundingBox(100.0 + step, 100.0, 160.0 + step, 240.0),
            model_code="m",
            model_sha256="a" * 64,
        )
        tracker.update(
            source_session_id="s1",
            frame_index=step,
            pts_sec=float(step) * 0.5,
            detections=(det,),
            target_labels=frozenset({"person"}),
        )
    snaps = tracker.snapshot_tracks()
    assert len(snaps) == 1
    assert len(snaps[1].history) == 32
    assert snaps[1].history[-1].cx == 130.0 + 39

    # Missing past max_missed evicts track and frees snapshot history.
    for step in range(40, 43):
        tracker.update(
            source_session_id="s1",
            frame_index=step,
            pts_sec=float(step) * 0.5,
            detections=(),
            target_labels=frozenset({"person"}),
        )
    assert tracker.snapshot_tracks() == {}


def test_postprocessor_registry_dispatches_yolo_and_custom_architectures() -> None:
    import pytest

    from app.inference.postprocessing.registry import (
        get_postprocessor,
        register_postprocessor,
        supported_architectures,
    )

    assert "yolo" in supported_architectures()
    assert callable(get_postprocessor("yolo"))

    def custom_decoder(raw_output, **_kw):  # type: ignore[no-untyped-def]
        return ()

    register_postprocessor("custom_pose", custom_decoder)
    assert get_postprocessor("custom_pose") is custom_decoder
    with pytest.raises(ValueError, match="unsupported model architecture"):
        get_postprocessor("missing_arch")


def test_runtime_structured_domain_errors_return_code_message_and_trace_id(tmp_path) -> None:
    token = "runtime_domain_err_token_123456"
    settings = Settings(_env_file=None, work_dir=tmp_path, control_token=token)
    with TestClient(create_app(settings)) as client:
        unauth = client.get("/internal/runtime/v1/runs")
        assert unauth.status_code == 401
        unauth_body = unauth.json()
        assert unauth_body["code"] == RuntimeErrorCode.UNAUTHORIZED.value
        assert unauth_body["traceId"]

        missing = client.get(
            f"/internal/runtime/v1/runs/{uuid4()}",
            headers={"X-Runtime-Token": token},
        )
        assert missing.status_code == 404
        missing_body = missing.json()
        assert missing_body["code"] == RuntimeErrorCode.RUN_NOT_FOUND.value
        assert "Run not found" in missing_body["message"]


def test_parsed_task_spec_preserves_zero_track_fps_and_preview_defaults() -> None:
    parsed = parse_task_spec(
        {
            "scenarios": [
                {"taskScenarioId": "bind-01", "scenarioCode": "fire_detect", "trackFps": 0},
                {
                    "taskScenarioId": "bind-02",
                    "scenarioCode": "helmet_missing",
                    "inferFps": 0.000278,
                },
            ],
            "inferenceResolution": {"width": 640, "height": 360},
            "runtime": {"preview": {"annotatedMode": "ON_DEMAND", "width": 960, "height": 540}},
        }
    )
    assert parsed.scenarios[0].trackFps == 0.0
    assert parsed.scenarios[1].inferFps == 0.000278
    assert parsed.inferenceResolution is not None
    assert (parsed.inferenceResolution.width, parsed.inferenceResolution.height) == (640, 360)
    prev = parsed.preview_config()
    assert prev.annotatedMode == PreviewMode.ON_DEMAND.value
    assert (prev.width, prev.height) == (960, 540)
