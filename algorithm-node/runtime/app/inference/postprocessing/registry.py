"""Extensible model postprocessor dispatch registry by model architecture."""

from __future__ import annotations

from collections.abc import Mapping
from typing import Any, Protocol

from numpy.typing import NDArray

from app.inference.postprocessing.yolo import decode_yolo_output
from app.inference.preprocessing.letterbox import FrameTransform
from app.inference.types import Detection


class PostprocessorFn(Protocol):
    def __call__(
        self,
        raw_output: NDArray[Any],
        *,
        transform: FrameTransform,
        labels: Mapping[int, str],
        conf_threshold: float,
        iou_threshold: float,
        model_code: str,
        model_sha256: str,
    ) -> tuple[Detection, ...]: ...


_POSTPROCESSORS: dict[str, PostprocessorFn] = {
    "yolo": decode_yolo_output,
}


def register_postprocessor(architecture: str, fn: PostprocessorFn) -> None:
    _POSTPROCESSORS[architecture.strip().lower()] = fn


def get_postprocessor(architecture: str) -> PostprocessorFn:
    key = architecture.strip().lower()
    fn = _POSTPROCESSORS.get(key)
    if fn is None:
        raise ValueError(f"unsupported model architecture: {architecture}")
    return fn


def supported_architectures() -> frozenset[str]:
    return frozenset(_POSTPROCESSORS)
