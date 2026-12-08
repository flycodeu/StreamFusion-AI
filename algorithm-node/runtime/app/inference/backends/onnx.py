"""ONNX Runtime object detection backend with explicit provider reporting."""

from __future__ import annotations

import logging
import os
from pathlib import Path
from time import perf_counter
from typing import Any, Literal

import numpy as np
from numpy.typing import NDArray

from app.inference.postprocessing.registry import get_postprocessor
from app.inference.preprocessing.letterbox import prepare_rgb
from app.inference.types import InferenceResult, WarmupInfo
from app.model_loading.manifest import ModelManifest

LOG = logging.getLogger("streamfusion.runtime.onnx")


def _select_providers(
    available: list[str],
    preference: Literal["auto", "cuda", "cpu"],
) -> list[str]:
    if preference == "cpu":
        if "CPUExecutionProvider" not in available:
            raise RuntimeError("CPUExecutionProvider unavailable in onnxruntime")
        return ["CPUExecutionProvider"]
    if preference == "cuda":
        if "CUDAExecutionProvider" not in available:
            raise RuntimeError(f"CUDAExecutionProvider unavailable; available={available}")
        return ["CUDAExecutionProvider", "CPUExecutionProvider"]
    ordered: list[str] = [
        p for p in ("CUDAExecutionProvider", "CPUExecutionProvider") if p in available
    ]
    return ordered or available


class OnnxDetectorBackend:
    def __init__(
        self,
        manifest: ModelManifest,
        artifact_path: Path,
        sha256: str,
        *,
        device_preference: Literal["auto", "cuda", "cpu"] = "auto",
        intra_threads: int = 0,
        inter_threads: int = 1,
    ) -> None:
        self.manifest = manifest
        self.model_code = manifest.modelCode
        self.model_sha256 = sha256
        self.artifact_path = artifact_path
        self.device_preference = device_preference
        self.intra_threads = max(0, int(intra_threads))
        self.inter_threads = max(1, int(inter_threads))
        self._session: Any = None
        self._input_name: str = ""
        self._active_provider: str = "UNLOADED"

    def load(self) -> None:
        import onnxruntime as ort  # type: ignore[import-untyped]

        available = list(ort.get_available_providers())
        providers = _select_providers(available, self.device_preference)
        sess_options = ort.SessionOptions()
        resolved_intra = (
            self.intra_threads
            if self.intra_threads > 0
            else max(1, min(4, (os.cpu_count() or 4) // 2))
        )
        sess_options.intra_op_num_threads = resolved_intra
        sess_options.inter_op_num_threads = self.inter_threads
        session = ort.InferenceSession(
            str(self.artifact_path),
            sess_options=sess_options,
            providers=providers,
        )
        active = list(session.get_providers())
        if not active:
            raise RuntimeError("onnxruntime created session with no active providers")
        if self.device_preference == "cuda" and active[0] != "CUDAExecutionProvider":
            raise RuntimeError(
                f"CUDA requested explicitly but active provider fell back to {active}"
            )
        inputs = session.get_inputs()
        if not inputs:
            raise ValueError("ONNX model exposes zero inputs")
        self._session = session
        self._input_name = str(inputs[0].name)
        self._active_provider = str(active[0])
        LOG.info(
            "Model loaded model=%s sha256=%s provider=%s requested=%s",
            self.model_code,
            self.model_sha256[:12],
            self._active_provider,
            self.device_preference,
        )

    def warmup(self) -> WarmupInfo:
        if self._session is None:
            self.load()
        assert self._session is not None
        dummy = np.zeros(
            (self.manifest.inputHeight, self.manifest.inputWidth, 3), dtype=np.uint8
        )
        t0 = perf_counter()
        result = self.detect(dummy, frame_index=-1, conf_threshold=0.99)
        latency_ms = (perf_counter() - t0) * 1000.0
        if result.status != "OK":
            raise RuntimeError(f"warmup failed: {result.error_reason}")
        return WarmupInfo(
            backend="onnxruntime",
            provider=self._active_provider,
            device=self._active_provider.replace("ExecutionProvider", "").lower() or "cpu",
            latency_ms=round(latency_ms, 2),
            input_shape=(1, 3, self.manifest.inputHeight, self.manifest.inputWidth),
        )

    def detect(
        self,
        frame_rgb: NDArray[np.uint8],
        *,
        frame_index: int,
        conf_threshold: float,
    ) -> InferenceResult:
        if self._session is None:
            return InferenceResult(
                status="LOAD_ERROR",
                model_code=self.model_code,
                model_sha256=self.model_sha256,
                backend="onnxruntime",
                provider=self._active_provider,
                frame_index=frame_index,
                latency_ms=0.0,
                error_reason="model session not loaded",
            )
        t0 = perf_counter()
        try:
            prepared, transform = prepare_rgb(
                frame_rgb,
                self.manifest.inputWidth,
                self.manifest.inputHeight,
                letterbox=self.manifest.letterbox,
            )
            if self.manifest.colorSpace == "BGR":
                prepared = prepared[:, :, ::-1]
            chw = np.transpose(prepared, (2, 0, 1)).astype(np.float32) * float(
                self.manifest.normalizeScale
            )
            batch = np.ascontiguousarray(chw[None, ...], dtype=np.float32)
            outputs = self._session.run(None, {self._input_name: batch})
            raw = outputs[0]
            postprocess = get_postprocessor(self.manifest.architecture)
            detections = postprocess(
                raw,
                transform=transform,
                labels=self.manifest.labels,
                conf_threshold=conf_threshold,
                iou_threshold=self.manifest.iouThreshold,
                model_code=self.model_code,
                model_sha256=self.model_sha256,
            )
        except ValueError as exc:
            return InferenceResult(
                status="PARSE_ERROR",
                model_code=self.model_code,
                model_sha256=self.model_sha256,
                backend="onnxruntime",
                provider=self._active_provider,
                frame_index=frame_index,
                latency_ms=round((perf_counter() - t0) * 1000.0, 2),
                error_reason=str(exc),
            )
        except Exception as exc:
            return InferenceResult(
                status="LOAD_ERROR",
                model_code=self.model_code,
                model_sha256=self.model_sha256,
                backend="onnxruntime",
                provider=self._active_provider,
                frame_index=frame_index,
                latency_ms=round((perf_counter() - t0) * 1000.0, 2),
                error_reason=f"{type(exc).__name__}: {exc}",
            )
        return InferenceResult(
            status="OK",
            model_code=self.model_code,
            model_sha256=self.model_sha256,
            backend="onnxruntime",
            provider=self._active_provider,
            frame_index=frame_index,
            latency_ms=round((perf_counter() - t0) * 1000.0, 2),
            detections=detections,
        )

    def close(self) -> None:
        self._session = None
        self._active_provider = "UNLOADED"
