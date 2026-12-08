"""Abstract detector backend protocol."""

from __future__ import annotations

from typing import Protocol

import numpy as np
from numpy.typing import NDArray

from app.inference.types import InferenceResult, WarmupInfo


class DetectorBackend(Protocol):
    model_code: str
    model_sha256: str

    def load(self) -> None: ...

    def warmup(self) -> WarmupInfo: ...

    def detect(
        self,
        frame_rgb: NDArray[np.uint8],
        *,
        frame_index: int,
        conf_threshold: float,
    ) -> InferenceResult: ...

    def close(self) -> None: ...
