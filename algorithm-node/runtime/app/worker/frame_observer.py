"""Evaluate one decoded frame. The caller owns scheduling, leases and model lifetime."""

from __future__ import annotations

import logging
from collections.abc import Callable
from dataclasses import dataclass, field
from datetime import datetime
from typing import TYPE_CHECKING, Any

from app.core.enums import ReasonCode, RunPhase, RunState
from app.core.time_utils import utc_now_iso
from app.worker.shared_dispatch import confidence_floor

if TYPE_CHECKING:
    import numpy as np
    from numpy.typing import NDArray

    from app.events.engine import EventEngine, TriggeredEvent
    from app.evidence.capture_worker import CaptureWorker
    from app.evidence.packager import EvidencePackager
    from app.inference.backends.base import DetectorBackend
    from app.inference.types import DrawPrimitive, InferenceResult
    from app.scenes.base import ScenarioPlugin, TrackSnapshot
    from app.tracking.iou_tracker import IoUTracker
    from app.worker.binding_setup import PreparedBinding

LOG = logging.getLogger("streamfusion.worker.pipeline")


@dataclass(slots=True)
class FrameObserver:
    """Own the scene state shared by synchronous inference and queued results."""

    bindings: dict[str, PreparedBinding]
    plugins: dict[str, ScenarioPlugin]
    backends: dict[str, DetectorBackend]
    trackers: dict[str, IoUTracker]
    tracked_labels_by_model: dict[str, frozenset[str]]
    engine: EventEngine
    packager: EvidencePackager
    capture: CaptureWorker
    emit_fn: Callable[[dict[str, Any]], None]
    max_consecutive_infer_errors: int
    reported_first_running: bool = field(default=False, init=False)
    last_observed_at: str | None = field(default=None, init=False)
    err_counts: dict[str, int] = field(default_factory=dict, init=False)

    def reset(self, session_id: str | None) -> None:
        self.engine.interrupt_all()
        for tracker in self.trackers.values():
            tracker.reset(session_id)
        self.err_counts.clear()

    def _record_status(self, mkey: str, res: InferenceResult) -> str | None:
        if res.status == "OK":
            self.err_counts[mkey] = 0
            return None
        next_count = self.err_counts.get(mkey, 0) + 1
        self.err_counts[mkey] = next_count
        detail = f"{res.model_code} {res.status}: {res.error_reason or 'inference failed'}"
        if next_count in {1, 5} or next_count >= self.max_consecutive_infer_errors:
            LOG.warning(
                "Model inference error model=%s count=%d/%d status=%s reason=%s",
                res.model_code,
                next_count,
                self.max_consecutive_infer_errors,
                res.status,
                res.error_reason or "-",
            )
        if next_count == 1:
            self.emit_fn(
                {
                    "type": "status",
                    "state": RunState.DEGRADED.value,
                    "phase": RunPhase.INFERENCE_ERROR.value,
                    "reasonCode": ReasonCode.INFERENCE_ERROR.value,
                    "message": detail[:256],
                    "at": utc_now_iso(),
                }
            )
        return detail[:256] if next_count >= self.max_consecutive_infer_errors else None

    def _report_running(self, frame_ts: str) -> None:
        self.reported_first_running = True
        now_str = utc_now_iso()
        self.emit_fn(
            {
                "type": "status",
                "state": RunState.RUNNING.value,
                "phase": RunPhase.OBSERVING.value,
                "at": now_str,
                "lastHealthyAt": now_str,
                "lastFrameAt": frame_ts,
                "lastInferenceAt": now_str,
                "lastResultAt": frame_ts,
            }
        )

    def _track(
        self,
        key: str,
        result: InferenceResult,
        session: str,
        index: int,
        pts: float,
        due: tuple[str, ...],
        tracking: tuple[str, ...],
    ) -> tuple[dict[int, int], dict[int, TrackSnapshot]]:
        if result.status != "OK":
            return {}, {}
        tracker = self.trackers[key]
        labels = self.tracked_labels_by_model.get(key, frozenset())
        if any(self.bindings[bid].model_key == key for bid in tracking):
            ids = tracker.update(
                source_session_id=session,
                frame_index=index,
                pts_sec=pts,
                detections=result.detections,
                target_labels=labels,
            )
        elif any(
            self.bindings[bid].model_key == key and self.bindings[bid].track_fps > 0 for bid in due
        ):
            ids = tracker.match_readonly(
                source_session_id=session,
                detections=result.detections,
                target_labels=labels,
            )
        else:
            return {}, {}
        return ids, tracker.snapshot_tracks()

    def process(
        self,
        *,
        due_bindings: tuple[str, ...],
        track_due_bindings: tuple[str, ...] = (),
        source_session_id: str,
        frame_index: int,
        pts_sec: float,
        captured_at_utc: datetime,
        frame_ts: str,
        raw_rgb: NDArray[np.uint8],
        infer_rgb: NDArray[np.uint8],
        supplied: InferenceResult | None = None,
        on_observed: Callable[[str], None] | None = None,
        valid: Callable[[], bool] | None = None,
    ) -> tuple[dict[str, list[DrawPrimitive]], str | None]:
        from app.scenes.base import EvaluationContext

        infer_h, infer_w = int(infer_rgb.shape[0]), int(infer_rgb.shape[1])
        active_bindings = tuple(dict.fromkeys((*due_bindings, *track_due_bindings)))
        due_model_keys = {self.bindings[bid].model_key for bid in active_bindings}
        fatal_infer_error: str | None = None
        results_by_key: dict[str, InferenceResult] = {}
        for mkey in due_model_keys:
            active = tuple(b for b in active_bindings if self.bindings[b].model_key == mkey)
            res = supplied or self.backends[mkey].detect(
                infer_rgb,
                frame_index=frame_index,
                conf_threshold=confidence_floor(active, self.bindings),
            )
            results_by_key[mkey] = res
            error = self._record_status(mkey, res)
            fatal_infer_error = fatal_infer_error or error

        tracks = {
            key: self._track(
                key, res, source_session_id, frame_index, pts_sec, due_bindings, track_due_bindings
            )
            for key, res in results_by_key.items()
        }

        overlays_by_binding: dict[str, list[DrawPrimitive]] = {}
        for binding_id in due_bindings:
            binding = self.bindings[binding_id]
            plugin = self.plugins[binding_id]
            inf_res = results_by_key[binding.model_key]
            ctx_tracks, ctx_snaps = tracks[binding.model_key] if binding.track_fps > 0 else ({}, {})
            ctx = EvaluationContext(
                binding_id=binding_id,
                scenario_code=binding.scenario_code,
                source_session_id=source_session_id,
                frame_index=frame_index,
                pts_sec=pts_sec,
                frame_width=infer_w,
                frame_height=infer_h,
                inference=inf_res,
                track_ids=ctx_tracks,
                params=binding.params,
                hit_rule=binding.hit_rule,
                overlap_fraction=binding.overlap_fraction,
                regions=binding.regions,
                tracks=ctx_snaps,
            )
            if valid is not None and not valid():
                break
            judgments = plugin.evaluate(ctx)
            if valid is not None and not valid():
                break
            binding_overlays: list[DrawPrimitive] = []
            for judgment in judgments:
                binding_overlays.extend(judgment.overlays)
            overlays_by_binding[binding_id] = binding_overlays

            sample_interval = 1.0 / binding.infer_fps

            def handover(event: TriggeredEvent) -> bool:
                if valid is not None and not valid():
                    return False
                try:
                    self.packager.stage_event(
                        event,
                        frame_rgb=infer_rgb,
                        raw_frame_rgb=raw_rgb,
                        regions=self.bindings[event.binding_id].regions,
                        capture=self.capture,
                        on_delivery=lambda delivery: self.emit_fn(
                            {"type": "event", "delivery": delivery}
                        ),
                    )
                except Exception as exc:
                    LOG.warning(
                        "Trigger handover failed eventId=%s bindingId=%s error=%s",
                        event.event_id,
                        event.binding_id,
                        type(exc).__name__,
                    )
                    return False
                return True

            self.engine.process(
                binding_id=binding_id,
                scenario_code=binding.scenario_code,
                source_session_id=source_session_id,
                frame_index=frame_index,
                pts_sec=pts_sec,
                observed_at_utc=captured_at_utc,
                hold_seconds=float(binding.params.get("holdSeconds", 2.0) or 0.0),
                cooldown_seconds=float(binding.params.get("cooldownSeconds", 60.0) or 0.0),
                model_code=inf_res.model_code,
                model_sha256=inf_res.model_sha256,
                judgments=judgments,
                on_open=handover,
                evidence_policy=binding.evidence_policy,
                max_gap_seconds=max(3.0, 2.5 * sample_interval),
                clear_seconds=max(3.0, 2.0 * sample_interval),
            )

            if inf_res.status == "OK" and (valid is None or valid()):
                self.last_observed_at = frame_ts
                if not self.reported_first_running:
                    self._report_running(frame_ts)
                if on_observed is not None:
                    on_observed(binding_id)

        return overlays_by_binding, fatal_infer_error
