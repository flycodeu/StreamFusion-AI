from __future__ import annotations

import hashlib
import json
from datetime import UTC, datetime
from pathlib import Path

import av
import numpy as np
import pytest
from fastapi.testclient import TestClient
from pydantic import ValidationError

from app.events.engine import EvidencePolicy, TriggeredEvent
from app.evidence.packager import EvidencePackager
from app.inference.types import BoundingBox, DrawPrimitive
from app.main import create_app
from app.model_loading.registry import ModelRegistry
from app.settings import Settings
from app.sources.media import PyAvMediaSource
from app.worker.spec_models import parse_task_spec


def _write_test_mp4(path: Path, *, frames: int = 12, fps: int = 4) -> None:
    with av.open(str(path), mode="w") as container:
        stream = container.add_stream("mpeg4", rate=fps)
        stream.width = 160
        stream.height = 120
        stream.pix_fmt = "yuv420p"
        for i in range(frames):
            arr = np.zeros((120, 160, 3), dtype=np.uint8)
            arr[:, :, 0] = (i * 20) % 255
            frame = av.VideoFrame.from_ndarray(arr, format="rgb24")
            for pkt in stream.encode(frame):
                container.mux(pkt)
        for pkt in stream.encode():
            container.mux(pkt)


@pytest.mark.parametrize("field", ["preRecordSeconds", "postRecordSeconds"])
def test_recording_limits_apply_to_task_defaults_and_each_binding(field: str) -> None:
    for seconds in (0, 300):
        spec = parse_task_spec(
            {
                "runtime": {"evidence": {field: seconds}},
                "scenarios": [{"evidence": {field: seconds}}],
            }
        )
        assert getattr(spec.scenarios[0].evidence, field) == seconds
        assert getattr(spec.runtime.evidence, field) == seconds
    for seconds in (-1, 301):
        invalid = {"evidence": {field: seconds}}
        for payload in ({"runtime": invalid}, {"scenarios": [invalid]}):
            with pytest.raises(ValidationError, match=field):
                parse_task_spec(payload)


@pytest.mark.parametrize("save_raw", [True, False])
def test_pyav_decodes_mp4_and_stages_required_annotation(tmp_path: Path, save_raw: bool) -> None:
    video_path = tmp_path / "sample.mp4"
    _write_test_mp4(video_path, frames=8, fps=4)

    reader = PyAvMediaSource(str(video_path))
    decoded = list(reader.open_session())
    assert len(decoded) == 8
    assert decoded[0].pts_sec == 0.0
    assert decoded[-1].pts_sec > 1.5
    assert reader.health.eof_reached is True
    rgb = decoded[0].rgb()
    assert rgb.shape == (120, 160, 3)

    staging = tmp_path / "staging"
    packager = EvidencePackager(staging)
    spec = parse_task_spec(
        {"scenarios": [{"evidence": {"saveAnnotatedImage": False, "saveRawImage": save_raw}}]}
    )
    evidence = spec.scenarios[0].evidence
    assert spec.preview_config().annotatedMode == "OFF"
    event = TriggeredEvent(
        event_id="00000000-0000-4000-8000-000000000010",
        assignment_id="9001",
        task_version=2,
        run_id="00000000-0000-4000-8000-000000000001",
        binding_id="bind-01",
        scenario_code="helmet_missing",
        subject_key="track:1",
        observed_at_utc=datetime(2026, 12, 6, 10, 0, 2, tzinfo=UTC),
        pts_sec=2.0,
        frame_index=7,
        source_session_id=decoded[0].source_session_id,
        model_code="helmet_detector",
        model_sha256="a" * 64,
        confidence=0.91,
        reason_code="HELMET_NOT_WORN",
        overlays=(
            DrawPrimitive(
                kind="bbox",
                label="未戴安全帽",
                color_rgb=(220, 38, 38),
                bbox=BoundingBox(20, 20, 100, 100),
            ),
        ),
        evidence_policy=EvidencePolicy(
            save_raw_image=evidence.saveRawImage,
            save_annotated_image=evidence.saveAnnotatedImage,
        ),
    )

    delivery = packager.stage_event(event, frame_rgb=rgb, regions=[])
    by_kind = {img["kind"]: img for img in delivery["images"]}
    assert set(by_kind) == ({"RAW_IMAGE", "ANNOTATED_IMAGE"} if save_raw else {"ANNOTATED_IMAGE"})
    ann_bytes = Path(by_kind["ANNOTATED_IMAGE"]["path"]).read_bytes()
    if save_raw:
        assert Path(by_kind["RAW_IMAGE"]["path"]).read_bytes() != ann_bytes
    assert hashlib.sha256(ann_bytes).hexdigest() == by_kind["ANNOTATED_IMAGE"]["sha256"]

    # Pending events load from staging on supervisor start and clear on ACK.
    settings = Settings(_env_file=None, work_dir=tmp_path, evidence_staging_dir=staging)
    with TestClient(create_app(settings)) as client:
        pending = client.get("/internal/runtime/v1/events/pending").json()["items"]
        assert len(pending) == 1
        assert pending[0]["eventId"] == event.event_id
        ack = client.post(f"/internal/runtime/v1/events/{event.event_id}/ack").json()
        assert ack == {"acked": True}
        assert client.get("/internal/runtime/v1/events/pending").json()["items"] == []


def test_model_registry_reads_manifest_and_validates_sha256(tmp_path: Path) -> None:
    models_dir = tmp_path / "models" / "human_safety" / "v4"
    models_dir.mkdir(parents=True)
    weights = models_dir / "weights.onnx"
    weights.write_bytes(b"fake-onnx")
    sha = hashlib.sha256(b"fake-onnx").hexdigest()
    (models_dir / "manifest.json").write_text(
        json.dumps(
            {
                "modelCode": "human_safety_multitask_v4",
                "name": "安全帽与人体检测",
                "version": "4.0.0",
                "artifactPath": "weights.onnx",
                "sha256": sha,
                "inputWidth": 960,
                "inputHeight": 960,
                "labels": {"4": "helmet", "5": "person"},
                "scenarios": ["helmet_missing"],
                "scenarioRevisions": {"helmet_missing": "standard-1"},
            }
        ),
        encoding="utf-8",
    )
    registry = ModelRegistry(tmp_path / "models")
    installed = registry.scan()
    assert len(installed) == 1
    assert installed[0].sha256 == sha

    settings = Settings(_env_file=None, work_dir=tmp_path)
    with TestClient(create_app(settings)) as client:
        caps = client.get("/capabilities").json()
        assert caps["models"][0]["code"] == "human_safety_multitask_v4"
