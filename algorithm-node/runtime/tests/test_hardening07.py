"""Regression tests for ALGO-DEV-01 / ARCH-HARDENING-07 runtime fixes."""

from __future__ import annotations

import json
import sys
import types
from datetime import UTC, datetime
from pathlib import Path
from uuid import uuid4

import numpy as np
import pytest
from fastapi.testclient import TestClient

from app.config.settings import Settings
from app.events.engine import EvidencePolicy, TriggeredEvent
from app.evidence.packager import EvidencePackager
from app.inference.postprocessing.yolo import decode_yolo_output
from app.inference.preprocessing.letterbox import letterbox_rgb
from app.main import create_app
from app.model_loading import manifest as manifest_mod
from app.sources import media as media_mod
from app.sources import probe as probe_mod


def test_pending_events_pagination_limit_and_validation(tmp_path: Path) -> None:
    staging = tmp_path / "staging"
    packager = EvidencePackager(staging)
    rgb = np.zeros((32, 32, 3), dtype=np.uint8)
    t0 = datetime(2026, 12, 8, 10, 0, 0, tzinfo=UTC)
    policy = EvidencePolicy(save_raw_image=False, save_annotated_image=False)

    for idx in range(5):
        ev = TriggeredEvent(
            event_id=str(uuid4()),
            assignment_id="9001",
            task_version=1,
            run_id="run-page",
            binding_id="bind-01",
            scenario_code="fire_detect",
            subject_key=f"label:fire:{idx}",
            observed_at_utc=t0,
            pts_sec=float(idx),
            frame_index=idx,
            source_session_id="s1",
            model_code="fire_v1",
            model_sha256="a" * 64,
            confidence=0.9,
            reason_code="FIRE_DETECTED",
            overlays=(),
            evidence_policy=policy,
        )
        packager.stage_event(ev, frame_rgb=rgb)

    settings = Settings(_env_file=None, work_dir=tmp_path, evidence_staging_dir=staging)
    with TestClient(create_app(settings)) as client:
        res_2 = client.get("/internal/runtime/v1/events/pending?limit=2")
        assert res_2.status_code == 200
        assert len(res_2.json()["items"]) == 2

        res_all = client.get("/internal/runtime/v1/events/pending?limit=100")
        assert res_all.status_code == 200
        assert len(res_all.json()["items"]) == 5

        assert client.get("/internal/runtime/v1/events/pending?limit=0").status_code == 422
        assert client.get("/internal/runtime/v1/events/pending?limit=513").status_code == 422


def test_yolo_2class_standard_and_nan_inf_and_nms_free() -> None:
    frame = np.zeros((720, 1280, 3), dtype=np.uint8)
    _, transform = letterbox_rgb(frame, 640, 640)
    labels = {0: "fire", 1: "smoke"}

    # 1. Standard 2-class YOLO output shaped (8, 6): 4 bbox coords + 2 float probabilities.
    # Previously _looks_like_nms_free only checked col5 when shape == (6, 6).
    std_2class = np.zeros((8, 6), dtype=np.float32)
    std_2class[0] = [320.0, 320.0, 80.0, 100.0, 0.91, 0.04]
    std_2class[1] = [100.0, 200.0, 40.0, 40.0, 0.12, 0.85]
    # Also inject NaN and Inf rows to ensure decode skips them cleanly without raising.
    std_2class[2] = [float("nan"), 100.0, 20.0, 20.0, 0.95, 0.0]
    std_2class[3] = [100.0, 100.0, 20.0, 20.0, float("inf"), 0.0]

    dets = decode_yolo_output(
        std_2class,
        transform=transform,
        labels=labels,
        conf_threshold=0.5,
        iou_threshold=0.45,
        model_code="fire_smoke_v3",
        model_sha256="b" * 64,
    )
    assert len(dets) == 2
    assert {d.label for d in dets} == {"fire", "smoke"}

    # 2. Even if col5 happens to look integer-ish (0.0), w < cx means x2 < x1 -> NOT NMS-free.
    std_with_zero_prob = np.zeros((8, 6), dtype=np.float32)
    std_with_zero_prob[0] = [400.0, 300.0, 60.0, 80.0, 0.88, 0.0]
    dets2 = decode_yolo_output(
        std_with_zero_prob,
        transform=transform,
        labels=labels,
        conf_threshold=0.5,
        iou_threshold=0.45,
        model_code="fire_smoke_v3",
        model_sha256="b" * 64,
    )
    assert len(dets2) == 1
    assert dets2[0].label == "fire"
    assert dets2[0].bbox.width > 100.0

    # 3. Genuine NMS-free (3, 6): x1 < x2, y1 < y2, score, integer class_id.
    nms_free = np.array(
        [
            [200.0, 200.0, 300.0, 320.0, 0.93, 1.0],
            [10.0, 10.0, 20.0, 20.0, float("nan"), 0.0],
            [0.0, 0.0, 0.0, 0.0, 0.0, 0.0],
        ],
        dtype=np.float32,
    )
    dets3 = decode_yolo_output(
        nms_free,
        transform=transform,
        labels=labels,
        conf_threshold=0.5,
        iou_threshold=0.45,
        model_code="fire_smoke_nms",
        model_sha256="c" * 64,
    )
    assert len(dets3) == 1
    assert dets3[0].label == "smoke"


def test_manifest_sha256_cache_hits_and_invalidates_on_change(
    tmp_path: Path, monkeypatch: pytest.MonkeyPatch
) -> None:
    manifest_mod._SHA256_CACHE.clear()
    mdir = tmp_path / "fire"
    mdir.mkdir()
    weights = mdir / "weights.onnx"
    weights.write_bytes(b"weights-v1")
    manifest_path = mdir / "manifest.json"
    manifest_path.write_text(
        json.dumps(
            {
                "modelCode": "fire_v1",
                "name": "fire",
                "artifactPath": "weights.onnx",
                "labels": {"0": "fire"},
                "scenarios": ["fire_detect"],
            }
        ),
        encoding="utf-8",
    )

    hash_calls = 0
    orig_hash = manifest_mod.file_sha256

    def _spy_hash(path: Path) -> str:
        nonlocal hash_calls
        hash_calls += 1
        return orig_hash(path)

    monkeypatch.setattr(manifest_mod, "file_sha256", _spy_hash)

    _, _, sha1 = manifest_mod.load_manifest(manifest_path)
    _, _, sha2 = manifest_mod.load_manifest(manifest_path)
    assert sha1 == sha2
    assert hash_calls == 1

    # Modify artifact contents -> size changes, forcing cache miss & recomputation.
    weights.write_bytes(b"weights-v2-modified")
    _, _, sha3 = manifest_mod.load_manifest(manifest_path)
    assert sha3 != sha1
    assert hash_calls == 2


def test_media_and_probe_only_inject_rtsp_transport_for_rtsp_scheme(
    monkeypatch: pytest.MonkeyPatch,
) -> None:
    seen_options: list[dict[str, str]] = []

    class _FakeContainer:
        class _Streams:
            video: list[object] = []

        streams = _Streams()

        def close(self) -> None:
            pass

    def _fake_open(
        _url: object,
        *,
        options: dict[str, str] | None = None,
        container_options: dict[str, str] | None = None,
        **_k: object,
    ) -> _FakeContainer:
        seen_options.append(dict(container_options or options or {}))
        return _FakeContainer()

    fake_av = types.ModuleType("av")
    fake_av.open = _fake_open  # type: ignore[attr-defined]
    monkeypatch.setitem(sys.modules, "av", fake_av)

    src_http = media_mod.PyAvMediaSource("http://192.168.1.10/live.flv")
    with pytest.raises(RuntimeError):
        list(src_http.open_session())
    assert "rtsp_transport" not in seen_options[-1]
    assert "stimeout" not in seen_options[-1]
    assert "rw_timeout" in seen_options[-1]

    with pytest.raises(RuntimeError):
        probe_mod.probe_source("rtmp://192.168.1.10/live/app")
    assert "rtsp_transport" not in seen_options[-1]

    with pytest.raises(RuntimeError):
        probe_mod.probe_source("rtsp://192.168.1.10/stream1")
    assert seen_options[-1].get("rtsp_transport") == "tcp"
    assert "stimeout" in seen_options[-1]
