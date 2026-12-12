from __future__ import annotations

import json
from dataclasses import replace
from pathlib import Path
from unittest.mock import Mock

import pytest

from app.inference.types import BoundingBox, Detection, InferenceResult
from app.scenes.base import EvaluationContext
from app.scenes.plugins.helmet_missing.plugin import HelmetMissingPlugin
from app.worker.binding_setup import prepare_bindings
from app.worker.spec_models import ParsedTaskSpec


def _ctx(
    detections: tuple[Detection, ...],
    *,
    status: str = "OK",
    expected_model_code: str = "human_safety_multitask_v4",
    infer_missing: bool = True,
) -> tuple[HelmetMissingPlugin, EvaluationContext]:
    res = InferenceResult(
        status=status,  # type: ignore[arg-type]
        model_code=expected_model_code,
        model_sha256="a" * 64,
        backend="onnxruntime",
        provider="CPUExecutionProvider",
        frame_index=1,
        latency_ms=12.0,
        detections=detections,
    )
    ctx = EvaluationContext(
        binding_id="b1",
        scenario_code="helmet_missing",
        source_session_id="sess-1",
        frame_index=1,
        pts_sec=1.0,
        frame_width=1280,
        frame_height=720,
        inference=res,
        track_ids={i: i + 1 for i in range(len(detections))},
        params={"confidence": 0.5, "holdSeconds": 2, "cooldownSeconds": 60},
        hit_rule="BOTTOM_CENTER",
        overlap_fraction=None,
        regions=[],
    )
    plugin = HelmetMissingPlugin(
        expected_model_code=expected_model_code,
        infer_missing_from_person=infer_missing,
        default_min_height_px=60,
    )
    return plugin, ctx


def test_helmet_attribution_visibility_gates_and_model_isolation() -> None:
    m = "human_safety_multitask_v4"
    sha = "a" * 64

    # 1. Timeout yields UNDETERMINED rather than zero-target violation.
    plugin, ctx = _ctx((), status="TIMEOUT")
    out = plugin.evaluate(ctx)
    assert len(out) == 1 and out[0].verdict == "UNDETERMINED"

    # 2. One helmet shared across two adjacent people only marks one compliant, second unhelmeted.
    dets = (
        Detection(5, "person", 0.9, BoundingBox(100, 100, 220, 400), m, sha),
        Detection(4, "helmet", 0.9, BoundingBox(135, 95, 185, 145), m, sha),
        Detection(5, "person", 0.88, BoundingBox(400, 120, 520, 420), m, sha),
        # Another model's detections on the same frame must be ignored by this binding.
        Detection(5, "person", 0.99, BoundingBox(700, 120, 820, 420), "other_model", sha),
    )
    plugin, ctx = _ctx(dets, infer_missing=True)
    out = plugin.evaluate(ctx)
    verdicts = {item.subject_key: (item.verdict, item.reason_code) for item in out}
    assert verdicts["track:1"] == ("COMPLIANT", "HELMET_WORN")
    assert verdicts["track:3"] == ("VIOLATION", "HELMET_NOT_WORN")
    assert len(verdicts) == 2

    # 3. Visibility gates: TOO_SMALL, EDGE_CLIPPED, and HEAD_OCCLUDED produce UNDETERMINED.
    gated = (
        Detection(5, "person", 0.9, BoundingBox(50, 200, 80, 240), m, sha),  # height=40 < 60
        Detection(5, "person", 0.9, BoundingBox(200, 0, 320, 250), m, sha),  # y1=0 <= 4
        Detection(5, "person", 0.9, BoundingBox(500, 150, 620, 420), m, sha),  # front blocker
        Detection(5, "person", 0.9, BoundingBox(510, 180, 610, 430), m, sha),  # occluded head
    )
    plugin, ctx = _ctx(gated, infer_missing=True)
    out = plugin.evaluate(ctx)
    by_key = {item.subject_key: (item.verdict, item.reason_code) for item in out}
    assert by_key["track:1"] == ("UNDETERMINED", "TOO_SMALL")
    assert by_key["track:2"] == ("UNDETERMINED", "EDGE_CLIPPED")
    assert by_key["track:4"] == ("UNDETERMINED", "HEAD_OCCLUDED")
    assert by_key["track:3"] == ("VIOLATION", "HELMET_NOT_WORN")


def test_explicit_no_helmet_class_works_when_present() -> None:
    m = "explicit_helmet_v1"
    sha = "b" * 64
    dets = (
        Detection(0, "no_helmet", 0.87, BoundingBox(300, 100, 380, 190), m, sha),
        Detection(1, "helmet", 0.95, BoundingBox(600, 110, 670, 180), m, sha),
    )
    plugin, ctx = _ctx(dets, expected_model_code=m, infer_missing=False)
    out = plugin.evaluate(ctx)
    assert [(o.verdict, o.reason_code) for o in out] == [
        ("VIOLATION", "NO_HELMET_DETECTED"),
        ("COMPLIANT", "HELMET_WORN"),
    ]


@pytest.mark.parametrize(
    ("defaults", "overrides", "expected"),
    [
        ({}, {}, "HELMET_NOT_WORN"),
        ({"minPersonHeightPx": 180}, {}, "TOO_SMALL"),
        ({"minPersonHeightPx": 180}, {"minHeight": 100}, "HELMET_NOT_WORN"),
        ({"minPersonHeightPx": 80}, {"minHeight": 101}, "TOO_SMALL"),
        ({"inferMissingFromPerson": False}, {}, "NO_EXPLICIT_NO_HELMET_CLASS"),
        ({"inferMissingFromPerson": False}, {"inferMissingFromPerson": True}, "HELMET_NOT_WORN"),
        (
            {"inferMissingFromPerson": True},
            {"inferMissingFromPerson": False},
            "NO_EXPLICIT_NO_HELMET_CLASS",
        ),
    ],
)
def test_binding_resolves_task_node_and_builtin_defaults(
    tmp_path: Path,
    monkeypatch: pytest.MonkeyPatch,
    defaults: dict[str, object],
    overrides: dict[str, object],
    expected: str,
) -> None:
    code = "helmet_missing"
    model = tmp_path / "helmet"
    model.mkdir()
    (model / "weights.onnx").write_bytes(b"fixture")
    (model / "manifest.json").write_text(
        json.dumps(
            {
                "modelCode": "helmet",
                "name": "helmet",
                "artifactPath": "weights.onnx",
                "labels": {"0": "person", "1": "helmet"},
                "scenarios": [code],
                "scenarioRevisions": {code: "standard-2"},
            }
        ),
        encoding="utf-8",
    )
    monkeypatch.setattr("app.inference.backends.onnx.OnnxDetectorBackend", Mock())
    spec = ParsedTaskSpec.model_validate(
        {
            "scenarios": [
                {"scenarioCode": code, "params": overrides, "parameterRevision": "standard-2"},
                {"scenarioCode": code, "params": {"minHeight": 60, "inferMissingFromPerson": True}},
            ]
        }
    )
    bindings, plugins, _, _ = prepare_bindings(
        parsed_spec=spec, cfg={"modelsDir": str(tmp_path), "pluginDefaults": {code: defaults}}
    )
    _, ctx = _ctx(
        (Detection(0, "person", 0.9, BoundingBox(100, 100, 170, 200), "helmet", "a" * 64),),
        expected_model_code="helmet",
    )
    for key, reason in (("bind-01", expected), ("bind-02", "HELMET_NOT_WORN")):
        result = plugins[key].evaluate(replace(ctx, binding_id=key, params=bindings[key].params))
        assert result[0].reason_code == reason
    assert spec.scenarios[0].params == overrides
