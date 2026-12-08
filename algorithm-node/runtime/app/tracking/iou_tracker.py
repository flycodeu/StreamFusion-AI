"""Lightweight per-session IoU + velocity-centroid tracker (pure NumPy, zero extra deps)."""

from __future__ import annotations

import math
from collections import deque
from dataclasses import dataclass, field

from app.inference.postprocessing.yolo import bbox_iou
from app.inference.types import BoundingBox, Detection
from app.scenes.base import TrackPoint, TrackSnapshot


def _box_center(box: BoundingBox) -> tuple[float, float]:
    return (box.x1 + box.x2) * 0.5, (box.y1 + box.y2) * 0.5


def _norm_label(label: str) -> str:
    return label.strip().lower()


@dataclass
class TrackState:
    track_id: int
    label: str
    bbox: BoundingBox
    confidence: float
    last_frame_index: int
    last_pts_sec: float
    missed_updates: int = 0
    vx: float = 0.0
    vy: float = 0.0
    history: deque[TrackPoint] = field(default_factory=lambda: deque(maxlen=32))


class IoUTracker:
    """Assigns stable track_ids within a single decoded source session and model."""

    def __init__(
        self,
        *,
        iou_threshold: float = 0.25,
        max_missed: int = 4,
        max_center_distance_ratio: float = 1.5,
    ) -> None:
        self._iou_threshold = iou_threshold
        self._max_missed = max_missed
        self._max_center_distance_ratio = max(0.0, float(max_center_distance_ratio))
        self._session_id: str | None = None
        self._next_id = 1
        self._tracks: dict[int, TrackState] = {}

    def reset(self, session_id: str | None = None) -> None:
        self._session_id = session_id
        self._tracks.clear()

    def _apply_match(
        self,
        track: TrackState,
        det: Detection,
        frame_index: int,
        pts_sec: float,
    ) -> None:
        old_cx, old_cy = _box_center(track.bbox)
        new_cx, new_cy = _box_center(det.bbox)
        dt = pts_sec - track.last_pts_sec
        if dt > 1e-3:
            inst_vx = (new_cx - old_cx) / dt
            inst_vy = (new_cy - old_cy) / dt
            track.vx = 0.6 * inst_vx + 0.4 * track.vx
            track.vy = 0.6 * inst_vy + 0.4 * track.vy
        track.bbox = det.bbox
        track.confidence = det.confidence
        track.last_frame_index = frame_index
        track.last_pts_sec = pts_sec
        track.missed_updates = 0
        track.history.append(TrackPoint(pts_sec=pts_sec, cx=new_cx, cy=new_cy))

    def snapshot_tracks(self) -> dict[int, TrackSnapshot]:
        """Return immutable snapshots with bounded history for downstream scenario plugins."""
        return {
            tid: TrackSnapshot(
                track_id=tid,
                label=track.label,
                bbox=track.bbox,
                confidence=track.confidence,
                history=tuple(track.history),
                vx=track.vx,
                vy=track.vy,
            )
            for tid, track in self._tracks.items()
        }

    def match_readonly(
        self,
        *,
        source_session_id: str,
        detections: tuple[Detection, ...],
        target_labels: frozenset[str],
    ) -> dict[int, int]:
        """Map detections to existing active tracks by IoU without mutating tracker state."""
        if self._session_id != source_session_id or not self._tracks:
            return {}
        norm_targets = frozenset(_norm_label(lbl) for lbl in target_labels)
        candidates = [
            (idx, det, _norm_label(det.label))
            for idx, det in enumerate(detections)
            if _norm_label(det.label) in norm_targets
        ]
        pairs: list[tuple[float, int, int]] = []
        for det_idx, det, det_label in candidates:
            for tid, track in self._tracks.items():
                if track.label != det_label:
                    continue
                iou = bbox_iou(det.bbox, track.bbox)
                if iou >= self._iou_threshold:
                    pairs.append((iou, det_idx, tid))
        pairs.sort(key=lambda item: item[0], reverse=True)
        matched_dets: set[int] = set()
        matched_tracks: set[int] = set()
        det_to_track: dict[int, int] = {}
        for _iou, det_idx, tid in pairs:
            if det_idx in matched_dets or tid in matched_tracks:
                continue
            matched_dets.add(det_idx)
            matched_tracks.add(tid)
            det_to_track[det_idx] = tid
        return det_to_track

    def update(
        self,
        *,
        source_session_id: str,
        frame_index: int,
        pts_sec: float,
        detections: tuple[Detection, ...],
        target_labels: frozenset[str],
    ) -> dict[int, int]:
        """Match detections whose label is in target_labels to track_ids.

        Returns a mapping from detection index (in ``detections``) -> assigned ``track_id``.
        """
        if self._session_id != source_session_id:
            self.reset(source_session_id)

        norm_targets = frozenset(_norm_label(lbl) for lbl in target_labels)
        candidates = [
            (idx, det, _norm_label(det.label))
            for idx, det in enumerate(detections)
            if _norm_label(det.label) in norm_targets
        ]
        pairs: list[tuple[float, int, int]] = []
        for det_idx, det, det_label in candidates:
            for tid, track in self._tracks.items():
                if track.label != det_label:
                    continue
                iou = bbox_iou(det.bbox, track.bbox)
                if iou >= self._iou_threshold:
                    pairs.append((iou, det_idx, tid))
        pairs.sort(key=lambda item: item[0], reverse=True)

        matched_dets: set[int] = set()
        matched_tracks: set[int] = set()
        det_to_track: dict[int, int] = {}

        for _iou, det_idx, tid in pairs:
            if det_idx in matched_dets or tid in matched_tracks:
                continue
            matched_dets.add(det_idx)
            matched_tracks.add(tid)
            det_to_track[det_idx] = tid
            self._apply_match(self._tracks[tid], detections[det_idx], frame_index, pts_sec)

        # Fallback: match low-FPS displaced objects using velocity-predicted center distance.
        if self._max_center_distance_ratio > 0.0:
            dist_pairs: list[tuple[float, int, int]] = []
            for det_idx, det, det_label in candidates:
                if det_idx in matched_dets:
                    continue
                det_cx, det_cy = _box_center(det.bbox)
                det_area = max(1.0, det.bbox.width * det.bbox.height)
                for tid, track in self._tracks.items():
                    if tid in matched_tracks or track.label != det_label:
                        continue
                    track_area = max(1.0, track.bbox.width * track.bbox.height)
                    area_ratio = det_area / track_area
                    if area_ratio < 0.25 or area_ratio > 4.0:
                        continue
                    dt = max(0.0, min(5.0, pts_sec - track.last_pts_sec))
                    t_cx, t_cy = _box_center(track.bbox)
                    pred_cx = t_cx + track.vx * dt
                    pred_cy = t_cy + track.vy * dt
                    scale = max(
                        track.bbox.width,
                        track.bbox.height,
                        det.bbox.width,
                        det.bbox.height,
                        1.0,
                    )
                    norm_dist = math.hypot(det_cx - pred_cx, det_cy - pred_cy) / scale
                    if norm_dist <= self._max_center_distance_ratio:
                        dist_pairs.append((norm_dist, det_idx, tid))
            dist_pairs.sort(key=lambda item: item[0])
            for _dist, det_idx, tid in dist_pairs:
                if det_idx in matched_dets or tid in matched_tracks:
                    continue
                matched_dets.add(det_idx)
                matched_tracks.add(tid)
                det_to_track[det_idx] = tid
                self._apply_match(self._tracks[tid], detections[det_idx], frame_index, pts_sec)

        for det_idx, det, det_label in candidates:
            if det_idx in matched_dets:
                continue
            tid = self._next_id
            self._next_id += 1
            cx, cy = _box_center(det.bbox)
            self._tracks[tid] = TrackState(
                track_id=tid,
                label=det_label,
                bbox=det.bbox,
                confidence=det.confidence,
                last_frame_index=frame_index,
                last_pts_sec=pts_sec,
                history=deque([TrackPoint(pts_sec=pts_sec, cx=cx, cy=cy)], maxlen=32),
            )
            det_to_track[det_idx] = tid

        stale_ids: list[int] = []
        for tid, track in self._tracks.items():
            if tid not in matched_tracks and track.last_frame_index != frame_index:
                track.missed_updates += 1
                if track.missed_updates > self._max_missed:
                    stale_ids.append(tid)
        for tid in stale_ids:
            self._tracks.pop(tid, None)

        return det_to_track
