"""Decoded video frame model and PyAV decoder helpers (preserving full reference chains)."""

from __future__ import annotations

from dataclasses import dataclass
from datetime import datetime
from typing import Any

import numpy as np
from numpy.typing import NDArray


@dataclass
class DecodedFrame:
    """Presentation-ordered video frame with lazy YUV->RGB materialization."""

    source_session_id: str
    frame_index: int
    pts_sec: float
    captured_at_utc: datetime
    width: int
    height: int
    _av_frame: Any = None
    _rgb_cache: NDArray[np.uint8] | None = None

    def rgb(self) -> NDArray[np.uint8]:
        if self._rgb_cache is None:
            if self._av_frame is None:
                raise RuntimeError("decoded frame has neither cached rgb nor av frame")
            arr = np.asarray(self._av_frame.to_ndarray(format="rgb24"), dtype=np.uint8)
            arr.setflags(write=False)
            self._rgb_cache = arr
            # Drop reference to AVFrame once RGB copy is materialized.
            self._av_frame = None
        return self._rgb_cache

    @classmethod
    def from_rgb(
        cls,
        *,
        source_session_id: str,
        frame_index: int,
        pts_sec: float,
        captured_at_utc: datetime,
        rgb: NDArray[np.uint8],
    ) -> DecodedFrame:
        readonly = np.array(rgb, dtype=np.uint8, copy=True)
        readonly.setflags(write=False)
        return cls(
            source_session_id=source_session_id,
            frame_index=frame_index,
            pts_sec=pts_sec,
            captured_at_utc=captured_at_utc,
            width=int(readonly.shape[1]),
            height=int(readonly.shape[0]),
            _rgb_cache=readonly,
        )
