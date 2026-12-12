import json
from dataclasses import replace
from pathlib import Path
from unittest.mock import patch

from fastapi.testclient import TestClient

from app.main import create_app
from app.scenes import registry
from app.settings import Settings


def test_runtime_reports_empty_capabilities_without_fake_fallback(tmp_path: Path) -> None:
    with TestClient(create_app(Settings(_env_file=None, work_dir=tmp_path))) as client:
        response = client.get("/capabilities")
        assert response.status_code == 200
        info = response.json()
        assert info["runningTasks"] == 0
        assert info["models"] == []
        assert info["scenarios"] == []
        assert info["scenarioRevisions"] == {}
        assert info["scenarioTracking"] == {}
        assert "simulatedTasks" not in info
        assert client.post("/simulation/helmet", json={}).status_code == 404


def test_runtime_capabilities_intersect_installed_models_and_plugins(tmp_path: Path) -> None:
    models_dir = tmp_path / "models"
    m1 = models_dir / "fire_v3"
    m1.mkdir(parents=True)
    (m1 / "weights.onnx").write_bytes(b"fake-onnx")
    (m1 / "manifest.json").write_text(
        json.dumps(
            {
                "modelCode": "fire_v3",
                "name": "烟火识别",
                "version": "3.0.0",
                "artifactPath": "weights.onnx",
                "labels": {"0": "fire"},
                "scenarios": ["fire_detect", "unregistered_custom_scene"],
            }
        ),
        encoding="utf-8",
    )
    m2 = models_dir / "orphan_only"
    m2.mkdir(parents=True)
    (m2 / "weights.onnx").write_bytes(b"fake-onnx-2")
    (m2 / "manifest.json").write_text(
        json.dumps(
            {
                "modelCode": "orphan_only",
                "name": "无插件模型",
                "version": "1.0.0",
                "artifactPath": "weights.onnx",
                "labels": {"0": "unknown"},
                "scenarios": ["nonexistent_scene"],
            }
        ),
        encoding="utf-8",
    )

    with TestClient(
        create_app(Settings(_env_file=None, work_dir=tmp_path, models_dir=models_dir))
    ) as client:
        info = client.get("/capabilities").json()
        assert len(info["models"]) == 1
        assert info["models"][0]["code"] == "fire_v3"
        assert info["models"][0]["scenarios"] == ["fire_detect"]
        assert info["scenarios"] == ["fire_detect"]
        assert info["scenarioRevisions"] == {"fire_detect": "standard-1"}
        assert info["scenarioTracking"] == {"fire_detect": False}
        assert isinstance(info["inference"], dict)
        assert info["inference"]["configuredDevice"] == "auto"
        assert info["inference"]["activeDevice"] in {"cuda", "cpu", "unknown"}
        assert isinstance(info["inference"]["availableProviders"], list)

        # A new plugin only needs its descriptor and an installed model, not a second code list.
        base = registry.get_descriptor("fire_detect")
        assert base is not None
        with patch.dict(registry._SCENARIO_REGISTRY):
            registry.register_descriptor(
                replace(base, code="unregistered_custom_scene", requires_subject_tracking=True)
            )
            for headers in ({}, {"X-Runtime-Summary": "1"}):
                caps = client.get("/capabilities", headers=headers).json()
                assert caps["scenarioTracking"] == {
                    "fire_detect": False,
                    "unregistered_custom_scene": True,
                }
                assert caps["scenarioTracking"].keys() == caps["scenarioRevisions"].keys()
