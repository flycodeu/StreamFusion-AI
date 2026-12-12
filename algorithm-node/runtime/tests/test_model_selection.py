"""The same model inventory must lead to the same admission and worker choices."""

import asyncio
import hashlib
import json
from pathlib import Path
from typing import Any
from unittest.mock import Mock, patch

import pytest
from fastapi.testclient import TestClient

from app.config.settings import Settings
from app.core.errors import ConflictError, UpstreamError
from app.main import create_app
from app.model_loading.registry import ModelRegistry, ModelResolutionLimit
from app.worker.admission import ModelAdmission
from app.worker.binding_setup import SpecValidationFailed, prepare_bindings
from app.worker.protocol import StartRunRequest
from app.worker.spec_models import ParsedTaskSpec


def _install(
    root: Path,
    folder: str,
    code: str,
    version: str,
    revision: str,
    artifact: bytes | None = None,
    *,
    scene: str = "fire_detect",
    name: str | None = None,
) -> str:
    directory = root / folder
    directory.mkdir()
    raw = artifact or folder.encode()
    (directory / "weights.onnx").write_bytes(raw)
    manifest = {
        "modelCode": code,
        "name": f"{code}-{version}" if name is None else name,
        "version": version,
        "artifactPath": "weights.onnx",
        "labels": {str(i): f"class-{i:03d}" for i in range(80)},
        "scenarios": [scene],
        "scenarioRevisions": {scene: revision},
    }
    (directory / "manifest.json").write_text(json.dumps(manifest), encoding="utf-8")
    return hashlib.sha256(raw).hexdigest()


def _spec(revision: str, model: str | None = None, count: int = 1) -> ParsedTaskSpec:
    return ParsedTaskSpec.model_validate(
        {
            "scenarios": [
                {
                    "scenarioCode": "fire_detect",
                    "modelCode": model,
                    "parameterRevision": revision,
                }
                for _ in range(count)
            ]
        }
    )


def _settings(root: Path) -> Settings:
    options: dict[str, Any] = {"_env_file": None, "work_dir": root, "models_dir": root}
    return Settings(**options)


@pytest.mark.parametrize("reverse", [False, True])
def test_revision_filter_precedes_version_and_each_process_scans_once(
    tmp_path: Path, reverse: bool
) -> None:
    first, second = ("a", "b") if reverse else ("b", "a")
    compatible = _install(tmp_path, first, "fire", "1.0", "standard-2")
    latest = _install(tmp_path, second, "fire", "2.0", "standard-1")
    settings = _settings(tmp_path)
    with TestClient(create_app(settings)) as client:
        caps = client.get("/capabilities").json()
        assert caps["scenarioRevisions"] == {"fire_detect": "standard-2"}
        assert caps["models"][0]["sha256"] == latest
        assert caps["models"][0]["name"] == "fire-2.0"
    admission = ModelAdmission(settings)
    assert admission._resolve(_spec("standard-1"))["fire"][0] == latest
    spec = _spec("standard-2", count=2)
    scan = ModelRegistry.scan
    with patch.object(ModelRegistry, "scan", autospec=True, side_effect=scan) as scans:
        plan = admission._resolve(spec)
        assert plan["fire"][0] == compatible
        scans.assert_called_once()
    config = {"modelsDir": str(tmp_path), "pinnedModels": {"fire": compatible}}
    with (
        patch.object(ModelRegistry, "scan", autospec=True, side_effect=scan) as scans,
        patch("app.inference.backends.onnx.OnnxDetectorBackend") as detector,
    ):
        bindings, _, _, _ = prepare_bindings(parsed_spec=spec, cfg=config)
        assert len(bindings) == 2
        assert all(b.model_key == f"fire:{compatible}" for b in bindings.values())
        assert detector.call_args.args[2] == compatible
        scans.assert_called_once()


def test_mixed_revisions_share_the_latest_compatible_version_of_one_model(tmp_path: Path) -> None:
    _install(tmp_path, "a", "fire", "1", "standard-2")
    common = _install(tmp_path, "b", "fire", "2", "standard-2")
    _install(tmp_path, "c", "fire", "3", "standard-1")
    _install(tmp_path, "d", "alternative", "2.1", "standard-1")
    spec = _spec("standard-1", "fire", count=2)
    spec.scenarios[1].parameterRevision = "standard-2"
    plan = ModelAdmission(_settings(tmp_path))._resolve(spec)
    assert plan["fire"][0] == common
    with patch("app.inference.backends.onnx.OnnxDetectorBackend") as detector:
        bindings, _, backends, _ = prepare_bindings(
            parsed_spec=spec, cfg={"modelsDir": str(tmp_path)}
        )
        assert len(bindings) == 2
        assert list(backends) == [f"fire:{common}"]
        detector.assert_called_once()

    spec.scenarios[0].modelCode = None
    assert ModelAdmission(_settings(tmp_path))._resolve(spec) == plan
    spec.scenarios.extend(_spec("standard-1", "missing").scenarios)
    assert ModelAdmission(_settings(tmp_path))._resolve(spec) == {}


@pytest.mark.parametrize("reverse", [False, True])
@pytest.mark.parametrize("fallback_scene", ["fire_detect", "smoke_detect"])
def test_incompatible_versions_use_a_different_auto_model_only_when_needed(
    tmp_path: Path, reverse: bool, fallback_scene: str
) -> None:
    fire = _install(tmp_path, "a3", "a", "3", "standard-1")
    smoke = _install(tmp_path, "a2", "a", "2", "standard-1", scene="smoke_detect")
    fallback = _install(tmp_path, "b1", "b", "1", "standard-1", scene=fallback_scene)
    spec = _spec("standard-1", count=2)
    spec.scenarios[1].scenarioCode = "smoke_detect"
    if reverse:
        spec.scenarios.reverse()
    admission = ModelAdmission(_settings(tmp_path))
    expected = {"a": smoke if fallback_scene == "fire_detect" else fire, "b": fallback}
    plan = admission._resolve(spec)
    assert {code: entry[0] for code, entry in plan.items()} == expected
    config = {"modelsDir": str(tmp_path), "pinnedModels": expected}
    with patch("app.inference.backends.onnx.OnnxDetectorBackend") as detector:
        bindings, _, _, _ = prepare_bindings(parsed_spec=spec, cfg=config)
        assert detector.call_count == 2
        for binding in bindings.values():
            code = "b" if binding.scenario_code == fallback_scene else "a"
            assert binding.model_key == f"{code}:{expected[code]}"
    for binding_spec in spec.scenarios:
        binding_spec.modelCode = "a"
    with pytest.raises(ConflictError, match="incompatible versions"):
        admission._resolve(spec)


def test_invalid_model_name_is_isolated_before_inventory_and_selection(tmp_path: Path) -> None:
    _install(tmp_path, "a", "bad", "3", "standard-1", name="   ")
    _install(tmp_path, "b", "good", "2", "standard-1", name="  Fire  ")
    settings = _settings(tmp_path)
    with TestClient(create_app(settings)) as client:
        summary = client.get("/capabilities", headers={"X-Runtime-Summary": "1"}).json()
        assert summary["models"] == [{"code": "good", "name": "Fire", "scenarios": ["fire_detect"]}]
    assert set(ModelAdmission(settings)._resolve(_spec("standard-1"))) == {"good"}


def test_explicit_choice_has_priority_and_independent_auto_versions_remain_latest(
    tmp_path: Path,
) -> None:
    _install(tmp_path, "a3", "a", "3", "standard-1")
    _install(tmp_path, "a2", "a", "2", "standard-1", scene="smoke_detect")
    _install(tmp_path, "b1", "b", "1", "standard-1")
    _install(tmp_path, "c4", "c", "4", "standard-1", scene="smoke_detect")
    spec = _spec("standard-1", count=2)
    spec.scenarios[1].scenarioCode = "smoke_detect"
    admission = ModelAdmission(_settings(tmp_path))
    assert set(admission._resolve(spec)) == {"a", "c"}
    spec.scenarios[1].modelCode = "a"
    assert set(admission._resolve(spec)) == {"a", "b"}


@pytest.mark.parametrize("reverse", [False, True])
def test_reassigns_only_automatic_choices_when_later_scenes_conflict(
    tmp_path: Path, reverse: bool
) -> None:
    _install(tmp_path, "a4", "a", "4", "standard-1")
    smoke = _install(tmp_path, "a2", "a", "2", "standard-1", scene="smoke_detect")
    fire = _install(tmp_path, "b1", "b", "1", "standard-1")
    pinned = _install(tmp_path, "c4", "c", "4", "standard-1", scene="fire_smoke")
    _install(tmp_path, "c2", "c", "2", "standard-1", scene="smoke_detect")
    _install(tmp_path, "d1", "d", "1", "standard-1", scene="fire_smoke")
    spec = _spec("standard-1", count=32)
    spec.scenarios[0].scenarioCode = "fire_smoke"
    spec.scenarios[0].modelCode = "c"
    spec.scenarios[1].scenarioCode = "smoke_detect"
    if reverse:
        spec.scenarios.reverse()
    expected = {"a": smoke, "b": fire, "c": pinned}
    plan = ModelAdmission(_settings(tmp_path))._resolve(spec)
    assert {code: entry[0] for code, entry in plan.items()} == expected
    config = {"modelsDir": str(tmp_path), "pinnedModels": expected}
    with patch("app.inference.backends.onnx.OnnxDetectorBackend") as detector:
        bindings, _, _, _ = prepare_bindings(parsed_spec=spec, cfg=config)
        assert len(bindings) == 32
        assert detector.call_count == 3
        for binding in bindings.values():
            code = {"fire_detect": "b", "smoke_detect": "a", "fire_smoke": "c"}[
                binding.scenario_code
            ]
            assert binding.model_key == f"{code}:{expected[code]}"


def test_unrelated_choices_do_not_multiply_the_cost_of_an_impossible_group(tmp_path: Path) -> None:
    # 29 independent binary decisions precede three scenes requiring three versions
    # of only two model codes. No choice in the first 29 can fix that conflict.
    scenes = [f"s{i:02}" for i in range(32)]
    for i, scene in enumerate(scenes):
        for prefix in ("a", "b"):
            code = prefix + scene if i < 29 else prefix
            _install(tmp_path, prefix + scene, code, str(i), "standard-1", scene=scene)
    spec = _spec("standard-1", count=len(scenes))
    for binding, scene in zip(spec.scenarios, scenes, strict=True):
        binding.scenarioCode = scene
    with pytest.raises(ConflictError, match="incompatible versions"):
        ModelAdmission(_settings(tmp_path))._resolve(spec)


def test_search_limit_is_distinct_from_a_version_conflict(tmp_path: Path) -> None:
    _install(tmp_path, "fire", "a", "1", "standard-1")
    spec = _spec("standard-1", count=32)
    with patch("app.model_loading.registry._MAX_MODEL_CHOICES", 1):
        assert len(ModelRegistry(tmp_path).resolve_bindings(spec.scenarios)) == 32
    req = StartRunRequest.model_construct(streamUrl="rtsp://fixture", spec=spec.model_dump())
    with patch("app.model_loading.registry._MAX_MODEL_CHOICES", 0):
        with pytest.raises(ModelResolutionLimit):
            ModelRegistry(tmp_path).resolve_bindings(spec.scenarios)
        with pytest.raises(UpstreamError, match="search budget"):
            asyncio.run(ModelAdmission(_settings(tmp_path)).resolve(req))


def test_numeric_versions_explicit_selection_and_compatibility(tmp_path: Path) -> None:
    old = _install(tmp_path, "a", "legacy", "1.9.0", "standard-1")
    new = _install(tmp_path, "b", "current", "1.10.0", "standard-2")
    admission = ModelAdmission(_settings(tmp_path))
    assert admission._resolve(_spec("standard-1"))["current"][0] == new
    assert admission._resolve(_spec("standard-1", "legacy"))["legacy"][0] == old
    assert admission._resolve(_spec("standard-2", "legacy")) == {}
    assert admission._resolve(_spec("none-1")) == {}
    assert admission._resolve(_spec("standard-1", "not_installed")) == {}
    with (
        patch("app.inference.backends.onnx.OnnxDetectorBackend") as detector,
        pytest.raises(SpecValidationFailed, match="standard-2"),
    ):
        prepare_bindings(
            parsed_spec=_spec("standard-2", "legacy"), cfg={"modelsDir": str(tmp_path)}
        )
    detector.assert_not_called()


def test_conflicting_artifacts_are_not_advertised_or_loaded(tmp_path: Path) -> None:
    _install(tmp_path, "a", "fire", "2", "standard-1")
    _install(tmp_path, "b", "fire", "2", "standard-1")
    settings = _settings(tmp_path)
    with TestClient(create_app(settings)) as client:
        assert client.get("/capabilities").json()["models"] == []
    assert ModelAdmission(settings)._resolve(_spec("standard-1")) == {}
    _install(tmp_path, "c", "fire", "1", "standard-2", b"same")
    _install(tmp_path, "d", "fire", "1", "standard-2", b"same")
    assert len(ModelRegistry(tmp_path).scan()) == 1


def test_changed_manifest_with_unchanged_artifact_is_detected_at_worker_start(
    tmp_path: Path,
) -> None:
    digest = _install(tmp_path, "a", "fire", "1", "standard-1")
    spec = _spec("standard-1")
    plan = ModelAdmission(_settings(tmp_path))._resolve(spec)
    config = {
        "modelsDir": str(tmp_path),
        "pinnedModels": {"fire": digest},
        "pinnedModelSignatures": {"fire": plan["fire"][1]},
    }
    path = tmp_path / "a" / "manifest.json"
    manifest = json.loads(path.read_text(encoding="utf-8"))
    manifest["inputWidth"] = 640
    path.write_text(json.dumps(manifest), encoding="utf-8")
    with (
        patch("app.inference.backends.onnx.OnnxDetectorBackend") as detector,
        pytest.raises(SpecValidationFailed, match="changed after admission"),
    ):
        prepare_bindings(parsed_spec=spec, cfg=config)
    detector.assert_not_called()


def test_agent_summary_omits_labels_and_inference_details_but_full_catalog_keeps_them(
    tmp_path: Path, monkeypatch: pytest.MonkeyPatch
) -> None:
    for i in range(64):
        _install(tmp_path, f"m{i}", f"m{i}", "1", "standard-1")
    inference = Mock(return_value={"configuredDevice": "cpu"})
    monkeypatch.setattr("app.capabilities._inference_inventory", inference)
    with TestClient(create_app(_settings(tmp_path))) as client:
        summary = client.get("/capabilities", headers={"X-Runtime-Summary": "1"})
        assert summary.status_code == 200
        assert len(summary.content) < 32768
        models = summary.json()["models"]
        assert len(models) == 64
        assert set(models[0]) == {"code", "name", "scenarios"}
        inference.assert_not_called()
        full = client.get("/capabilities")
        assert len(full.content) > 32768
        assert len(full.json()["models"][0]["labels"]) == 80
        assert full.json()["inference"] == {"configuredDevice": "cpu"}
        inference.assert_called_once()
