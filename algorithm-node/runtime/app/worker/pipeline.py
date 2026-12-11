"""Media decode, multi-model inference, per-model tracking, event & preview pipeline."""

from __future__ import annotations

import logging
import sys
import threading
from collections.abc import Callable
from datetime import datetime
from pathlib import Path
from time import monotonic
from typing import TYPE_CHECKING, Any

from app.core.enums import ReasonCode, RunPhase, RunState, SpecFailureCode
from app.core.time_utils import utc_now_iso
from app.worker.binding_setup import (
    PreparedBinding,
    SpecValidationFailed,
    build_preview_publisher,
    emit_spec_error,
    prepare_bindings,
    resize_for_inference,
)
from app.worker.spec_models import parse_task_spec

if TYPE_CHECKING:
    import numpy as np
    from numpy.typing import NDArray

    from app.events.engine import EventEngine, TriggeredEvent
    from app.evidence.capture_worker import CaptureWorker
    from app.evidence.packager import EvidencePackager
    from app.inference.backends.onnx import OnnxDetectorBackend
    from app.inference.types import DrawPrimitive
    from app.scenes.base import ScenarioPlugin
    from app.tracking.iou_tracker import IoUTracker

LOG = logging.getLogger("streamfusion.worker.pipeline")
_DEFAULT_MAX_CONSECUTIVE_INFERENCE_ERRORS = 10
_MAX_SOURCE_RECONNECTS = 5

__all__ = [
    "PreparedBinding",
    "merge_fresh_overlays",
    "resize_for_inference",
    "run_media_pipeline",
]


def merge_fresh_overlays(
    cache: dict[str, tuple[float, list[DrawPrimitive], float]],
    current_pts: float,
) -> list[DrawPrimitive]:
    """Prune stale per-binding overlay caches past TTL and merge remaining primitives."""
    merged: list[DrawPrimitive] = []
    stale_keys: list[str] = []
    for binding_id, (pts_sec, overlays, ttl_sec) in cache.items():
        if abs(current_pts - pts_sec) > ttl_sec:
            stale_keys.append(binding_id)
            continue
        merged.extend(overlays)
    for key in stale_keys:
        cache.pop(key, None)
    return merged


def _process_due_frame(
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
    bindings: dict[str, PreparedBinding],
    plugins: dict[str, ScenarioPlugin],
    backends: dict[str, OnnxDetectorBackend],
    trackers: dict[str, IoUTracker],
    tracked_labels_by_model: dict[str, frozenset[str]],
    engine: EventEngine,
    packager: EvidencePackager,
    capture: CaptureWorker,
    emit_fn: Callable[[dict[str, Any]], None],
    reported_first_running: bool,
    consecutive_infer_errors: dict[str, int] | None = None,
    max_consecutive_infer_errors: int = _DEFAULT_MAX_CONSECUTIVE_INFERENCE_ERRORS,
) -> tuple[dict[str, list[DrawPrimitive]], bool, str | None]:
    from app.scenes.base import EvaluationContext, TrackSnapshot

    infer_h, infer_w = int(infer_rgb.shape[0]), int(infer_rgb.shape[1])
    active_bindings = tuple(dict.fromkeys((*due_bindings, *track_due_bindings)))
    due_model_keys = {bindings[bid].model_key for bid in active_bindings}
    err_counts = consecutive_infer_errors if consecutive_infer_errors is not None else {}
    fatal_infer_error: str | None = None

    results_by_key: dict[str, Any] = {}
    for mkey in due_model_keys:
        confs = [
            float(bindings[bid].params.get("confidence", 0.5))
            for bid in active_bindings
            if bindings[bid].model_key == mkey
        ]
        conf_floor = max(0.05, min(confs) * 0.5) if confs else 0.25
        res = backends[mkey].detect(
            infer_rgb,
            frame_index=frame_index,
            conf_threshold=conf_floor,
        )
        results_by_key[mkey] = res
        if res.status == "OK":
            err_counts[mkey] = 0
        else:
            next_count = err_counts.get(mkey, 0) + 1
            err_counts[mkey] = next_count
            detail = f"{res.model_code} {res.status}: {res.error_reason or 'inference failed'}"
            if next_count in {1, 5} or next_count >= max_consecutive_infer_errors:
                LOG.warning(
                    "Model inference error model=%s count=%d/%d status=%s reason=%s",
                    res.model_code,
                    next_count,
                    max_consecutive_infer_errors,
                    res.status,
                    res.error_reason or "-",
                )
            if next_count == 1:
                emit_fn(
                    {
                        "type": "status",
                        "state": RunState.DEGRADED.value,
                        "phase": RunPhase.INFERENCE_ERROR.value,
                        "reasonCode": ReasonCode.INFERENCE_ERROR.value,
                        "message": detail[:256],
                        "at": utc_now_iso(),
                    }
                )
            if next_count >= max_consecutive_infer_errors and fatal_infer_error is None:
                fatal_infer_error = detail[:256]

    track_due_set = set(track_due_bindings)
    track_maps: dict[str, dict[int, int]] = {}
    track_snapshots: dict[str, dict[int, TrackSnapshot]] = {}
    for mkey, res in results_by_key.items():
        if res.status != "OK":
            track_maps[mkey] = {}
            track_snapshots[mkey] = {}
            continue
        labels = tracked_labels_by_model.get(mkey, frozenset())
        wants_track_update = any(
            bindings[bid].model_key == mkey and bid in track_due_set for bid in track_due_bindings
        )
        if wants_track_update:
            track_maps[mkey] = trackers[mkey].update(
                source_session_id=source_session_id,
                frame_index=frame_index,
                pts_sec=pts_sec,
                detections=res.detections,
                target_labels=labels,
            )
            track_snapshots[mkey] = trackers[mkey].snapshot_tracks()
        else:
            wants_readonly = any(
                bindings[bid].model_key == mkey and bindings[bid].track_fps > 0.0
                for bid in due_bindings
            )
            if wants_readonly:
                track_maps[mkey] = trackers[mkey].match_readonly(
                    source_session_id=source_session_id,
                    detections=res.detections,
                    target_labels=labels,
                )
                track_snapshots[mkey] = trackers[mkey].snapshot_tracks()
            else:
                track_maps[mkey] = {}
                track_snapshots[mkey] = {}

    overlays_by_binding: dict[str, list[DrawPrimitive]] = {}
    for binding_id in due_bindings:
        binding = bindings[binding_id]
        plugin = plugins[binding_id]
        inf_res = results_by_key[binding.model_key]
        ctx_tracks = track_maps[binding.model_key] if binding.track_fps > 0.0 else {}
        ctx_snaps = track_snapshots[binding.model_key] if binding.track_fps > 0.0 else {}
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
        judgments = plugin.evaluate(ctx)
        binding_overlays: list[DrawPrimitive] = []
        for judgment in judgments:
            binding_overlays.extend(judgment.overlays)
        overlays_by_binding[binding_id] = binding_overlays

        sample_interval = 1.0 / max(binding.infer_fps, 1e-4)
        if not reported_first_running and inf_res.status == "OK":
            reported_first_running = True
            now_str = utc_now_iso()
            emit_fn(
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

        def handover(event: TriggeredEvent) -> bool:
            try:
                packager.stage_event(
                    event,
                    frame_rgb=infer_rgb,
                    raw_frame_rgb=raw_rgb,
                    regions=bindings[event.binding_id].regions,
                    capture=capture,
                    on_delivery=lambda delivery: emit_fn({"type": "event", "delivery": delivery}),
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

        engine.process(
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

    return overlays_by_binding, reported_first_running, fatal_infer_error


def run_media_pipeline(
    payload: dict[str, Any],
    spec: dict[str, Any],
    stop_event: threading.Event,
    windows_lock: threading.Lock,
    windows_state: list[tuple[datetime, datetime]],
    interval: float,
    *,
    emit_fn: Callable[[dict[str, Any]], None],
    preview_lock: threading.Lock | None = None,
    preview_state: dict[str, Any] | None = None,
) -> int:
    stream_url = str(payload.get("streamUrl") or "").strip()
    cfg = payload.get("runtimeConfig")
    if not isinstance(cfg, dict):
        return emit_spec_error(
            emit_fn, SpecFailureCode.INVALID_SPEC, "runtimeConfig missing for media stream run"
        )

    staging_dir_raw = cfg.get("stagingDir")
    if not isinstance(staging_dir_raw, str) or not staging_dir_raw.strip():
        return emit_spec_error(
            emit_fn, SpecFailureCode.INVALID_SPEC, "runtimeConfig.stagingDir missing"
        )

    try:
        parsed_spec = parse_task_spec(spec)
        bindings, plugins, backends, tracked_labels_by_model = prepare_bindings(
            parsed_spec=parsed_spec,
            cfg=cfg,
        )
    except (ValueError, SpecValidationFailed) as exc:
        reason = (
            exc.reason_code
            if isinstance(exc, SpecValidationFailed)
            else SpecFailureCode.INVALID_SPEC
        )
        message = exc.message if isinstance(exc, SpecValidationFailed) else str(exc)
        return emit_spec_error(emit_fn, reason, message)

    from app.events.engine import EventEngine
    from app.evidence.capture_worker import CaptureWorker
    from app.evidence.packager import EvidencePackager
    from app.sampling.scheduler import BindingSchedule, SamplingScheduler
    from app.scenes.registry import requires_subject_tracking
    from app.sources.media import MediaSourceError, PyAvMediaSource, is_file_source
    from app.tracking.iou_tracker import IoUTracker

    for b in bindings.values():
        hold_val = float(b.params.get("holdSeconds", 2.0) or 0.0)
        if requires_subject_tracking(b.scenario_code) and b.track_fps <= 0.0 and hold_val > 0.0:
            LOG.warning(
                "Tracking disabled (trackFps=0) on bindingId=%s scenario=%s with holdSeconds=%.2f; "
                "untracked detections will draw overlays without cross-frame alarm accumulation",
                b.binding_id,
                b.scenario_code,
                hold_val,
            )

    schedules = [
        BindingSchedule(binding_id=b.binding_id, infer_fps=b.infer_fps, track_fps=b.track_fps)
        for b in bindings.values()
    ]
    scheduler = SamplingScheduler(schedules)
    trackers: dict[str, IoUTracker] = {mkey: IoUTracker() for mkey in backends}
    engine = EventEngine(
        assignment_id=str(payload["assignmentId"]),
        task_version=int(payload["taskVersion"]),
        run_id=str(payload["runId"]),
    )
    packager = EvidencePackager(
        Path(staging_dir_raw),
        max_bytes=int(cfg.get("evidenceMaxBytes", 512 * 1024 * 1024)),
    )

    capture = CaptureWorker()
    is_file = is_file_source(stream_url)
    infer_res = parsed_spec.inferenceResolution
    loop_playback = bool(parsed_spec.localSource and parsed_spec.localSource.loopPlayback)
    preview_pub = build_preview_publisher(
        run_id=str(payload["runId"]),
        parsed_spec=parsed_spec,
        cfg=cfg,
        preview_lock=preview_lock,
        preview_state=preview_state,
    )

    initial_regions: list[dict[str, Any]] = []
    for binding in bindings.values():
        if binding.regions:
            initial_regions.extend(binding.regions)
    if not initial_regions:
        initial_regions = list(parsed_spec.defaultRegions)

    latest_overlays_by_binding: dict[str, tuple[float, list[DrawPrimitive], float]] = {}

    reconnect_backoff = 1.0
    reconnect_attempts = 0
    last_hb = monotonic()
    reported_first_running = False
    was_in_window: bool | None = None
    empty_passes = 0
    raw_max_err = cfg.get(
        "maxConsecutiveInferenceErrors",
        _DEFAULT_MAX_CONSECUTIVE_INFERENCE_ERRORS,
    )
    max_consecutive_infer_errors = (
        max(1, int(raw_max_err))
        if isinstance(raw_max_err, (int, float)) and not isinstance(raw_max_err, bool)
        else _DEFAULT_MAX_CONSECUTIVE_INFERENCE_ERRORS
    )
    consecutive_infer_errors: dict[str, int] = {}

    def _reset_session_state(session_id: str | None = None) -> None:
        engine.interrupt_all()
        for tr in trackers.values():
            tr.reset(session_id)
        latest_overlays_by_binding.clear()
        consecutive_infer_errors.clear()

    try:
        while not stop_event.is_set():
            source = PyAvMediaSource(stream_url)
            if is_file:
                enable_pacing = getattr(source, "enable_realtime_pacing", None)
                if callable(enable_pacing):
                    enable_pacing(stop_event)
            frames_in_pass = 0
            try:
                for decoded in source.open_session():
                    if stop_event.is_set():
                        break
                    frames_in_pass += 1
                    reconnect_backoff = 1.0
                    reconnect_attempts = 0
                    with windows_lock:
                        window_pairs = tuple(windows_state)
                    decision = scheduler.evaluate_frame(
                        source_session_id=decoded.source_session_id,
                        pts_sec=decoded.pts_sec,
                        captured_at_utc=decoded.captured_at_utc,
                        windows=window_pairs,
                    )
                    if not decision.in_window:
                        _reset_session_state(decoded.source_session_id)
                        if was_in_window is not False and preview_pub is not None:
                            preview_pub.clear_frame()
                        was_in_window = False
                    else:
                        was_in_window = True

                    frame_ts = utc_now_iso(decoded.captured_at_utc)
                    did_infer = False
                    if decision.due_bindings or decision.track_due_bindings:
                        raw_rgb = decoded.rgb()
                        infer_rgb = resize_for_inference(raw_rgb, infer_res)
                        overlays_by_binding, reported_first_running, fatal_infer_error = (
                            _process_due_frame(
                                due_bindings=decision.due_bindings,
                                track_due_bindings=decision.track_due_bindings,
                                source_session_id=decoded.source_session_id,
                                frame_index=decoded.frame_index,
                                pts_sec=decoded.pts_sec,
                                captured_at_utc=decoded.captured_at_utc,
                                frame_ts=frame_ts,
                                raw_rgb=raw_rgb,
                                infer_rgb=infer_rgb,
                                bindings=bindings,
                                plugins=plugins,
                                backends=backends,
                                trackers=trackers,
                                tracked_labels_by_model=tracked_labels_by_model,
                                engine=engine,
                                packager=packager,
                                capture=capture,
                                emit_fn=emit_fn,
                                reported_first_running=reported_first_running,
                                consecutive_infer_errors=consecutive_infer_errors,
                                max_consecutive_infer_errors=max_consecutive_infer_errors,
                            )
                        )
                        did_infer = True
                        if fatal_infer_error is not None:
                            emit_fn(
                                {
                                    "type": "status",
                                    "state": RunState.DEGRADED.value,
                                    "phase": RunPhase.INFERENCE_ERROR.value,
                                    "reasonCode": ReasonCode.INFERENCE_ERROR.value,
                                    "message": fatal_infer_error,
                                    "at": utc_now_iso(),
                                }
                            )
                            sys.stderr.write(f"INFERENCE_ERROR: {fatal_infer_error}\n")
                            return 1

                        if decision.due_bindings:
                            for bid, b_overlays in overlays_by_binding.items():
                                b_ttl = max(0.6, min(3.0, 1.5 / max(bindings[bid].infer_fps, 0.5)))
                                latest_overlays_by_binding[bid] = (
                                    decoded.pts_sec,
                                    b_overlays,
                                    b_ttl,
                                )
                            merged_overlays = merge_fresh_overlays(
                                latest_overlays_by_binding, decoded.pts_sec
                            )
                            if preview_pub is not None:
                                preview_pub.submit(
                                    infer_rgb, merged_overlays, initial_regions, force=True
                                )
                        elif (
                            decision.in_window and preview_pub is not None and preview_pub.is_due()
                        ):
                            overlays_fresh = merge_fresh_overlays(
                                latest_overlays_by_binding, decoded.pts_sec
                            )
                            preview_pub.submit(infer_rgb, overlays_fresh, initial_regions)
                    else:
                        if decision.in_window and preview_pub is not None and preview_pub.is_due():
                            overlays_fresh = merge_fresh_overlays(
                                latest_overlays_by_binding, decoded.pts_sec
                            )
                            preview_rgb = resize_for_inference(decoded.rgb(), infer_res)
                            preview_pub.submit(preview_rgb, overlays_fresh, initial_regions)

                    now_mono = monotonic()
                    if now_mono - last_hb >= interval:
                        last_hb = now_mono
                        now_str = utc_now_iso()
                        hb_phase = (
                            (
                                RunPhase.OBSERVING
                                if reported_first_running
                                else RunPhase.CONNECTING_SOURCE
                            )
                            if decision.in_window
                            else RunPhase.IDLE_WINDOW
                        ).value
                        hb_state = (
                            RunState.RUNNING
                            if (reported_first_running or not decision.in_window)
                            else RunState.CONNECTING
                        ).value
                        hb_payload: dict[str, Any] = {
                            "type": "heartbeat",
                            "state": hb_state,
                            "phase": hb_phase,
                            "at": now_str,
                            "lastHealthyAt": now_str,
                            "lastFrameAt": frame_ts,
                        }
                        if did_infer:
                            hb_payload["lastInferenceAt"] = now_str
                        emit_fn(hb_payload)

                if not is_file and not stop_event.is_set():
                    raise MediaSourceError("live media source ended")
                _reset_session_state()
                if preview_pub is not None:
                    preview_pub.clear_frame()
                if is_file:
                    if loop_playback and not stop_event.is_set():
                        if frames_in_pass == 0:
                            empty_passes += 1
                            if empty_passes >= 3:
                                sys.stderr.write(
                                    "media file yielded no frames during loop playback\n"
                                )
                                return 1
                        else:
                            empty_passes = 0
                        emit_fn(
                            {
                                "type": "status",
                                "state": RunState.RUNNING.value,
                                "phase": RunPhase.LOOP_RESTART.value,
                                "at": utc_now_iso(),
                            }
                        )
                        stop_event.wait(0.2)
                        continue
                    emit_fn(
                        {
                            "type": "status",
                            "state": RunState.RUNNING.value,
                            "phase": RunPhase.EOF_COMPLETED.value,
                            "at": utc_now_iso(),
                        }
                    )
                    break
            except MediaSourceError as exc:
                _reset_session_state()
                if preview_pub is not None:
                    preview_pub.clear_frame()
                if stop_event.is_set() or is_file:
                    if not stop_event.is_set() and is_file:
                        sys.stderr.write(f"media file error: {type(exc).__name__}\n")
                        return 1
                    break
                now_str = utc_now_iso()
                emit_fn(
                    {
                        "type": "status",
                        "state": RunState.RECONNECTING.value,
                        "phase": RunPhase.RECONNECTING_SOURCE.value,
                        "at": now_str,
                        "lastHealthyAt": now_str,
                        "message": str(exc),
                    }
                )
                if reconnect_attempts >= _MAX_SOURCE_RECONNECTS:
                    return 1
                reconnect_attempts += 1
                stop_event.wait(reconnect_backoff)
                reconnect_backoff = min(30.0, reconnect_backoff * 2.0)
            finally:
                source.close()
    finally:
        capture.close()
        if preview_pub is not None:
            if preview_lock is not None and preview_state is not None:
                with preview_lock:
                    preview_state["publisher"] = None
            preview_pub.close()
        for backend in backends.values():
            backend.close()
    return 0
