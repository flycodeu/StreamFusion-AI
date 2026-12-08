from __future__ import annotations

import json
import sys
import time
from pathlib import Path
from uuid import uuid4

import av
import numpy as np
from fastapi.testclient import TestClient

from app.main import create_app
from app.model_loading.registry import ModelRegistry
from app.settings import Settings
from app.worker.protocol import StartRunRequest


def _write_test_mp4(path: Path, *, width: int = 160, height: int = 120, frames: int = 6) -> None:
    with av.open(str(path), mode="w") as container:
        stream = container.add_stream("mpeg4", rate=4)
        stream.width = width
        stream.height = height
        stream.pix_fmt = "yuv420p"
        for i in range(frames):
            arr = np.zeros((height, width, 3), dtype=np.uint8)
            arr[:, :, 1] = (i * 30) % 255
            frame = av.VideoFrame.from_ndarray(arr, format="rgb24")
            for pkt in stream.encode(frame):
                container.mux(pkt)
        for pkt in stream.encode():
            container.mux(pkt)


def _sample_payload(
    *,
    instance_id: str,
    assignment_id: str,
    task_id: str,
) -> dict[str, object]:
    return {
        "runId": str(uuid4()),
        "agentInstanceId": instance_id,
        "assignmentId": assignment_id,
        "taskId": task_id,
        "taskVersion": 1,
        "assignmentEpoch": 1,
        "sha256": "a" * 64,
        "spec": {"taskId": task_id, "scenarios": [{"scenarioCode": "helmet_missing"}]},
        "windows": [],
    }


def test_start_run_accepts_local_ids_and_rejects_malformed() -> None:
    valid = StartRunRequest.model_validate(
        _sample_payload(instance_id="local-1", assignment_id="local-12", task_id="local-12")
    )
    assert valid.assignmentId == "local-12"
    try:
        StartRunRequest.model_validate(
            _sample_payload(instance_id="local-1", assignment_id="local-0", task_id="local-0")
        )
    except ValueError:
        pass
    else:
        raise AssertionError("local-0 should be rejected")


def test_capabilities_and_model_registry_explicit_selection(tmp_path: Path) -> None:
    models_dir = tmp_path / "models"
    for code, version in (("helmet_v1", "1.0.0"), ("helmet_v2", "2.0.0")):
        mdir = models_dir / code
        mdir.mkdir(parents=True, exist_ok=True)
        (mdir / "weights.onnx").write_bytes(f"fake-{code}".encode())
        (mdir / "manifest.json").write_text(
            json.dumps(
                {
                    "modelCode": code,
                    "name": f"安全帽 {code}",
                    "version": version,
                    "artifactPath": "weights.onnx",
                    "labels": {"0": "person", "1": "helmet"},
                    "scenarios": ["helmet_missing"],
                    "scenarioRevisions": {"helmet_missing": "standard-1"},
                }
            ),
            encoding="utf-8",
        )

    registry = ModelRegistry(models_dir)
    auto_pick = registry.resolve_for_scenario("helmet_missing")
    assert auto_pick is not None and auto_pick.manifest.modelCode == "helmet_v2"

    explicit_pick = registry.resolve_for_scenario("helmet_missing", model_code="helmet_v1")
    assert explicit_pick is not None and explicit_pick.manifest.modelCode == "helmet_v1"

    assert registry.resolve_for_scenario("helmet_missing", model_code="missing") is None

    settings = Settings(_env_file=None, work_dir=tmp_path, models_dir=models_dir)
    with TestClient(create_app(settings)) as client:
        caps = client.get("/capabilities").json()
        by_code = {m["code"]: m for m in caps["models"]}
        assert set(by_code) == {"helmet_v1", "helmet_v2"}
        assert by_code["helmet_v1"]["version"] == "1.0.0"
        assert len(by_code["helmet_v1"]["sha256"]) == 64
        assert by_code["helmet_v1"]["labels"] == ["person", "helmet"]


def test_probe_source_decodes_mp4_and_rejects_missing_file(tmp_path: Path) -> None:
    video = tmp_path / "sample.mp4"
    _write_test_mp4(video, width=320, height=180)
    settings = Settings(_env_file=None, work_dir=tmp_path)

    with TestClient(create_app(settings)) as client:
        ok = client.post(
            "/internal/runtime/v1/sources/probe",
            json={"sourceUrl": str(video), "timeoutSeconds": 5.0},
        )
        assert ok.status_code == 200
        body = ok.json()
        assert body["width"] == 320
        assert body["height"] == 180
        assert body["isFile"] is True
        assert body["imageDataUrl"].startswith("data:image/jpeg;base64,")

        missing = client.post(
            "/internal/runtime/v1/sources/probe",
            json={"sourceUrl": str(tmp_path / "not-found.mp4")},
        )
        assert missing.status_code == 400


def test_scoped_fence_isolates_local_and_platform_runs(tmp_path: Path) -> None:
    settings = Settings(_env_file=None, work_dir=tmp_path, worker_heartbeat_seconds=0.2)
    plat_old = _sample_payload(instance_id="plat-old", assignment_id="9001", task_id="1001")
    local_run = _sample_payload(instance_id="local-1", assignment_id="local-1", task_id="local-1")

    with TestClient(create_app(settings)) as client:
        assert client.post("/internal/runtime/v1/runs", json=plat_old).status_code == 201
        assert client.post("/internal/runtime/v1/runs", json=local_run).status_code == 201

        deadline = time.monotonic() + 5.0
        while time.monotonic() < deadline:
            p_state = client.get(f"/internal/runtime/v1/runs/{plat_old['runId']}").json()[
                "actualState"
            ]
            l_state = client.get(f"/internal/runtime/v1/runs/{local_run['runId']}").json()[
                "actualState"
            ]
            if p_state == "RUNNING" and l_state == "RUNNING":
                break
            time.sleep(0.05)

        fenced = client.post(
            "/internal/runtime/v1/fence",
            json={"agentInstanceId": "plat-new", "scope": "PLATFORM"},
        )
        assert fenced.status_code == 200
        assert fenced.json() == {"fenced": 1}

        assert (
            client.get(f"/internal/runtime/v1/runs/{plat_old['runId']}").json()["actualState"]
            == "STOPPED"
        )
        assert (
            client.get(f"/internal/runtime/v1/runs/{local_run['runId']}").json()["actualState"]
            == "RUNNING"
        )


def test_eof_completed_worker_marks_stopped_completed(tmp_path: Path) -> None:
    script = tmp_path / "eof_worker.py"
    script.write_text(
        "import json, sys\n"
        "sys.stdin.readline()\n"
        "print(json.dumps({'type':'status','state':'RUNNING','phase':'EOF_COMPLETED',"
        "'at':'2026-12-07T00:00:00Z'}), flush=True)\n",
        encoding="utf-8",
    )
    settings = Settings(_env_file=None, work_dir=tmp_path, max_restarts=3)
    app = create_app(settings, worker_command_factory=lambda _req: [sys.executable, str(script)])
    payload = _sample_payload(instance_id="local-1", assignment_id="local-7", task_id="local-7")

    with TestClient(app) as client:
        assert client.post("/internal/runtime/v1/runs", json=payload).status_code == 201
        deadline = time.monotonic() + 5.0
        status_json: dict[str, object] = {}
        while time.monotonic() < deadline:
            status_json = client.get(f"/internal/runtime/v1/runs/{payload['runId']}").json()
            if status_json.get("actualState") in {"STOPPED", "FAILED"}:
                break
            time.sleep(0.05)
        assert status_json["actualState"] == "STOPPED"
        assert status_json["phase"] == "COMPLETED"
        assert status_json["restartCount"] == 0


def test_resize_for_inference_handles_presets_and_invalid_targets() -> None:
    from app.worker.runner import _resize_for_inference

    raw = np.zeros((1080, 1920, 3), dtype=np.uint8)
    raw[100:200, 300:400, 0] = 255

    assert _resize_for_inference(raw, None) is raw
    assert _resize_for_inference(raw, {"width": 1920, "height": 1080}) is raw
    assert _resize_for_inference(raw, {"width": 100, "height": 100}) is raw

    scaled = _resize_for_inference(raw, {"width": 640, "height": 360})
    assert scaled.shape == (360, 640, 3)
    assert scaled.dtype == np.uint8
    assert int(scaled[50, 115, 0]) > 200


def test_run_media_pipeline_loop_playback_and_inference_resolution(
    tmp_path: Path, monkeypatch: object
) -> None:
    import threading
    from collections.abc import Iterator
    from datetime import UTC, datetime, timedelta

    from _pytest.monkeypatch import MonkeyPatch
    from numpy.typing import NDArray

    from app.decoding.decoder import DecodedFrame
    from app.inference.types import InferenceResult
    from app.worker import runner

    assert isinstance(monkeypatch, MonkeyPatch)

    models_dir = tmp_path / "models"
    mdir = models_dir / "fire_v1"
    mdir.mkdir(parents=True)
    (mdir / "weights.onnx").write_bytes(b"onnx")
    (mdir / "manifest.json").write_text(
        json.dumps(
            {
                "modelCode": "fire_v1",
                "name": "火焰测试",
                "version": "1.0.0",
                "artifactPath": "weights.onnx",
                "labels": {"0": "fire"},
                "scenarios": ["fire_detect"],
                "scenarioRevisions": {"fire_detect": "standard-1"},
            }
        ),
        encoding="utf-8",
    )

    seen_shapes: list[tuple[int, ...]] = []
    emitted: list[dict[str, object]] = []
    stop_event = threading.Event()
    passes = 0

    class FakeBackend:
        def __init__(self, *_a: object, **_k: object) -> None:
            pass

        def load(self) -> None:
            pass

        def warmup(self) -> None:
            pass

        def detect(self, frame_rgb: NDArray[np.uint8], **_k: object) -> InferenceResult:
            seen_shapes.append(frame_rgb.shape)
            if len(seen_shapes) >= 2:
                stop_event.set()
            return InferenceResult(
                status="OK",
                model_code="fire_v1",
                model_sha256="b" * 64,
                backend="onnx",
                provider="CPUExecutionProvider",
                frame_index=1,
                latency_ms=1.0,
                detections=(),
            )

        def close(self) -> None:
            pass

    class FakeSource:
        def __init__(self, _url: str) -> None:
            pass

        def open_session(self) -> Iterator[DecodedFrame]:
            nonlocal passes
            passes += 1
            now = datetime.now(UTC)
            frame = np.zeros((1080, 1920, 3), dtype=np.uint8)
            yield DecodedFrame.from_rgb(
                source_session_id="sess-1",
                frame_index=passes,
                pts_sec=float(passes),
                captured_at_utc=now,
                rgb=frame,
            )

        def close(self) -> None:
            pass

    monkeypatch.setattr("app.inference.backends.onnx.OnnxDetectorBackend", FakeBackend)
    monkeypatch.setattr("app.sources.media.PyAvMediaSource", FakeSource)
    monkeypatch.setattr("app.sources.media.is_file_source", lambda _url: True)
    monkeypatch.setattr(runner, "_emit", emitted.append)

    now = datetime.now(UTC)
    payload = {
        "assignmentId": "local-1",
        "taskVersion": 1,
        "runId": str(uuid4()),
        "streamUrl": str(tmp_path / "sample.mp4"),
        "runtimeConfig": {
            "modelsDir": str(models_dir),
            "stagingDir": str(tmp_path / "staging"),
        },
    }
    spec = {
        "schemaVersion": "2.2",
        "sourceOrigin": "LOCAL_FILE",
        "localSource": {"loopPlayback": True},
        "inferenceResolution": {"width": 640, "height": 360},
        "scenarios": [
            {
                "taskScenarioId": "bind-01",
                "scenarioCode": "fire_detect",
                "inferFps": 1.0,
                "trackFps": 1.0,
                "params": {"confidence": 0.6, "holdSeconds": 1, "cooldownSeconds": 10},
                "hitRule": "BOTTOM_CENTER",
                "overlapFraction": None,
                "regions": [],
                "evidence": {"saveRawImage": False, "saveAnnotatedImage": False},
            }
        ],
    }
    windows = [
        {
            "start": (now - timedelta(minutes=1)).isoformat(),
            "end": (now + timedelta(minutes=5)).isoformat(),
        }
    ]
    rc = runner._run_media_pipeline(payload, spec, stop_event, threading.Lock(), windows, 0.2)
    assert rc == 0
    assert seen_shapes == [(360, 640, 3), (360, 640, 3)]
    assert any(item.get("phase") == "LOOP_RESTART" for item in emitted)
