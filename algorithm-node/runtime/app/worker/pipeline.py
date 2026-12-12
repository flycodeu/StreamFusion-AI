"""Media decode, multi-model inference, per-model tracking, event & preview pipeline."""

from __future__ import annotations

import logging
import random
import sys
import threading
from collections.abc import Callable
from datetime import UTC, datetime
from pathlib import Path
from time import monotonic
from typing import TYPE_CHECKING, Any

from app.core.enums import ReasonCode, RunPhase, RunState, SpecFailureCode
from app.core.time_utils import utc_now_iso
from app.sampling.frame_limit import FramePlan, FrameProgress
from app.worker.binding_setup import (
    PreparedBinding,
    SpecValidationFailed,
    build_preview_publisher,
    emit_spec_error,
    prepare_bindings,
    resize_for_inference,
)
from app.worker.frame_observer import FrameObserver
from app.worker.shared_dispatch import RunDispatch
from app.worker.spec_models import parse_task_spec

if TYPE_CHECKING:
    import numpy as np
    from numpy.typing import NDArray

    from app.inference.types import DrawPrimitive, InferenceResult
    from app.worker.model_pool import FrameRequest, ModelPool

LOG = logging.getLogger("streamfusion.worker.pipeline")
_DEFAULT_MAX_CONSECUTIVE_INFERENCE_ERRORS = 10
_RTSP_RETRY_DELAYS = (0.5, 1.0, 2.0, 4.0, 8.0)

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
    model_pool: ModelPool | None = None,
    is_authorized: Callable[[], bool] | None = None,
) -> int:
    try:
        return _run(
            payload,
            spec,
            stop_event,
            windows_lock,
            windows_state,
            interval,
            emit_fn,
            preview_lock,
            preview_state,
            model_pool,
            is_authorized,
        )
    finally:
        if model_pool is not None:
            run_id = str(payload["runId"])
            try:
                metrics = model_pool.metrics_for(run_id)
                if metrics is not None:
                    emit_fn(metrics)
            finally:
                model_pool.release(run_id)


def _run(
    payload: dict[str, Any],
    spec: dict[str, Any],
    stop_event: threading.Event,
    windows_lock: threading.Lock,
    windows_state: list[tuple[datetime, datetime]],
    interval: float,
    emit_fn: Callable[[dict[str, Any]], None],
    preview_lock: threading.Lock | None,
    preview_state: dict[str, Any] | None,
    model_pool: ModelPool | None,
    is_authorized: Callable[[], bool] | None,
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
        frame_plan = FramePlan.from_spec(spec)
        saved = payload.get("frameProgress")
        resume = FrameProgress.model_validate(saved) if frame_plan and saved else None
        bindings, plugins, backends, tracked_labels_by_model = prepare_bindings(
            parsed_spec=parsed_spec,
            cfg=cfg,
            model_pool=model_pool,
            run_id=str(payload["runId"]),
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
    from app.evidence.recorder import AlarmRecorder
    from app.sampling.scheduler import BindingSchedule, SamplingScheduler
    from app.scenes.registry import requires_subject_tracking
    from app.sources.media import MediaSourceError, PyAvMediaSource, is_file_source, is_rtsp_source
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

    def report_progress(progress: FrameProgress) -> None:
        emit_fn({"type": "frame_progress", "progress": progress.model_dump(mode="json")})

    scheduler = SamplingScheduler(schedules, frame_plan, resume=resume, report=report_progress)
    trackers: dict[str, IoUTracker] = {mkey: IoUTracker() for mkey in backends}
    engine = EventEngine(
        assignment_id=str(payload["assignmentId"]),
        task_version=int(payload["taskVersion"]),
        run_id=str(payload["runId"]),
    )
    pre_rolls = [
        policy.pre_record_seconds
        for binding in bindings.values()
        if (policy := binding.evidence_policy).recording_authorized
        and (policy.pre_record_seconds or policy.post_record_seconds)
    ]
    recorder = (
        AlarmRecorder(max(pre_rolls))
        if pre_rolls and not str(payload["assignmentId"]).startswith("local-")
        else None
    )
    packager = EvidencePackager(
        Path(staging_dir_raw),
        recorder=recorder,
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

    is_rtsp = is_rtsp_source(stream_url)
    standard_probe = False
    reconnect_attempts = 0
    latest_frame: str | None = None
    last_hb = monotonic()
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
    observer = FrameObserver(
        bindings=bindings,
        plugins=plugins,
        backends=backends,
        trackers=trackers,
        tracked_labels_by_model=tracked_labels_by_model,
        engine=engine,
        packager=packager,
        capture=capture,
        emit_fn=emit_fn,
        max_consecutive_infer_errors=max_consecutive_infer_errors,
    )

    overlay_lock = threading.Lock()
    last_inference: str | None = None
    fatal = threading.Event()

    def authorized() -> bool:
        return not stop_event.is_set() and (is_authorized is None or is_authorized())

    def windows() -> tuple[tuple[datetime, datetime], ...]:
        with windows_lock:
            return tuple(windows_state)

    def observe(
        due: tuple[str, ...],
        tracking: tuple[str, ...],
        session: str,
        index: int,
        pts: float,
        captured: datetime,
        raw: NDArray[np.uint8],
        rgb: NDArray[np.uint8],
        result: InferenceResult | None = None,
        valid: Callable[[], bool] | None = None,
    ) -> None:
        nonlocal last_inference
        frame_ts = utc_now_iso(captured)
        limit = scheduler.limit if result is None else None
        if limit is not None:

            def valid_current_frame() -> bool:
                now = datetime.now(UTC)
                return (
                    authorized()
                    and limit.contains(now)
                    and any(
                        start <= captured < end and start <= now < end for start, end in windows()
                    )
                )

            valid = valid_current_frame
        overlays, error = observer.process(
            due_bindings=due,
            track_due_bindings=tracking,
            source_session_id=session,
            frame_index=index,
            pts_sec=pts,
            captured_at_utc=captured,
            frame_ts=frame_ts,
            raw_rgb=raw,
            infer_rgb=rgb,
            supplied=result,
            on_observed=limit.observed if limit is not None else None,
            valid=valid,
        )
        if valid is not None and not valid():
            return
        last_inference = utc_now_iso()
        if error is not None:
            emit_fn(
                {
                    "type": "status",
                    "state": RunState.DEGRADED.value,
                    "phase": RunPhase.INFERENCE_ERROR.value,
                    "reasonCode": ReasonCode.INFERENCE_ERROR.value,
                    "message": error,
                    "at": utc_now_iso(),
                }
            )
            sys.stderr.write(f"INFERENCE_ERROR: {error}\n")
            fatal.set()
            return
        if due and preview_pub is not None:
            with overlay_lock:
                for bid, items in overlays.items():
                    ttl = max(0.6, min(3.0, 1.5 / max(bindings[bid].infer_fps, 0.5)))
                    latest_overlays_by_binding[bid] = (pts, items, ttl)
                merged = merge_fresh_overlays(latest_overlays_by_binding, pts)
                preview_pub.submit(rgb, merged, initial_regions, force=True)

    def on_result(job: FrameRequest, result: InferenceResult) -> None:
        observe(
            job.due,
            job.tracking,
            job.session_id,
            job.index,
            job.pts,
            job.captured,
            job.raw,
            job.rgb,
            result,
            job.valid,
        )

    dispatch = (
        RunDispatch(
            model_pool,
            str(payload["runId"]),
            bindings,
            scheduler,
            on_result,
            authorized,
            windows,
            float(cfg.get("stallTimeoutSeconds", 30.0)),
        )
        if model_pool is not None
        else None
    )

    def _reset_session_state(session_id: str | None = None, *, cancel: bool = True) -> None:
        if dispatch is not None:
            dispatch.finish_session(cancel=cancel)
        observer.reset(session_id)
        latest_overlays_by_binding.clear()

    try:
        while authorized():
            source = (
                PyAvMediaSource(stream_url, fast_rtsp=False)
                if standard_probe
                else PyAvMediaSource(stream_url)
            )
            if is_file:
                enable_pacing = getattr(source, "enable_realtime_pacing", None)
                if callable(enable_pacing):
                    enable_pacing(stop_event)
            frames_in_pass = 0
            current_session = None
            try:
                for decoded in source.open_session():
                    if not authorized():
                        return 0
                    if fatal.is_set() or (dispatch is not None and dispatch.failed.is_set()):
                        return 1
                    if current_session is not None and current_session != decoded.source_session_id:
                        _reset_session_state(decoded.source_session_id)
                        if preview_pub is not None:
                            preview_pub.clear_frame()
                    current_session = decoded.source_session_id
                    frames_in_pass += 1
                    reconnect_attempts = 0
                    with windows_lock:
                        window_pairs = tuple(windows_state)
                    decision = scheduler.evaluate_frame(
                        source_session_id=decoded.source_session_id,
                        pts_sec=decoded.pts_sec,
                        captured_at_utc=decoded.captured_at_utc,
                        windows=window_pairs,
                    )
                    if (not decision.in_window and was_in_window is not False) or (
                        decision.reset_observation and was_in_window
                    ):
                        _reset_session_state(decoded.source_session_id)
                        if preview_pub is not None:
                            preview_pub.clear_frame()
                    if dispatch is not None:
                        dispatch.frame(decoded.source_session_id, window_pairs)
                    if recorder is not None:
                        recorder.feed(
                            decoded,
                            scheduler.grant,
                            quota_reached=bool(scheduler.limit and scheduler.limit.complete()),
                        )
                    was_in_window = decision.in_window

                    frame_ts = utc_now_iso(decoded.captured_at_utc)
                    latest_frame = frame_ts
                    if frames_in_pass == 1 and not is_file:
                        # The first usable frame precedes the first successful business sample.
                        emit_fn(
                            {
                                "type": "status",
                                "state": RunState.CONNECTING.value,
                                "phase": RunPhase.CONNECTING_SOURCE.value,
                                "at": frame_ts,
                                "lastFrameAt": frame_ts,
                            }
                        )
                    if decision.due_bindings or decision.track_due_bindings:
                        raw_rgb = decoded.rgb()
                        infer_rgb = resize_for_inference(raw_rgb, infer_res)
                        if dispatch is not None:
                            dispatch.submit(decoded, decision, raw_rgb, infer_rgb)
                        else:
                            observe(
                                decision.due_bindings,
                                decision.track_due_bindings,
                                decoded.source_session_id,
                                decoded.frame_index,
                                decoded.pts_sec,
                                decoded.captured_at_utc,
                                raw_rgb,
                                infer_rgb,
                            )
                            if fatal.is_set():
                                return 1
                        del raw_rgb, infer_rgb
                    if (
                        decision.in_window
                        and not decision.due_bindings
                        and preview_pub is not None
                        and preview_pub.is_due()
                    ):
                        preview_rgb = resize_for_inference(decoded.rgb(), infer_res)
                        with overlay_lock:
                            overlays_fresh = merge_fresh_overlays(
                                latest_overlays_by_binding, decoded.pts_sec
                            )
                            preview_pub.submit(preview_rgb, overlays_fresh, initial_regions)
                        del preview_rgb

                    now_mono = monotonic()
                    if now_mono - last_hb >= interval:
                        last_hb = now_mono
                        now_str = utc_now_iso()
                        hb_phase = (
                            (
                                RunPhase.OBSERVING
                                if observer.reported_first_running
                                else RunPhase.CONNECTING_SOURCE
                            )
                            if decision.in_window
                            else RunPhase.IDLE_WINDOW
                        ).value
                        hb_state = (
                            RunState.RUNNING
                            if (observer.reported_first_running or not decision.in_window)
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
                        if last_inference is not None:
                            hb_payload["lastInferenceAt"] = last_inference
                        if observer.last_observed_at is not None:
                            hb_payload["lastResultAt"] = observer.last_observed_at
                        emit_fn(hb_payload)

                if not is_file and not stop_event.is_set():
                    raise MediaSourceError("live media source ended")
                _reset_session_state(cancel=not authorized())
                if fatal.is_set() or (dispatch is not None and dispatch.failed.is_set()):
                    return 1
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
                if stop_event.is_set() or is_file:
                    _reset_session_state()
                    if not stop_event.is_set() and is_file:
                        sys.stderr.write(f"media file error: {type(exc).__name__}\n")
                        return 1
                    break
                # Publish loss before cancelling queued frames. An in-flight model call
                # can take longer than the source notification budget.
                now_str = utc_now_iso()
                exhausted = reconnect_attempts >= len(_RTSP_RETRY_DELAYS)
                emit_fn(
                    {
                        "type": "status",
                        "state": RunState.RECONNECTING.value,
                        "phase": RunPhase.RECONNECTING_SOURCE.value,
                        "sourceReasonCode": exc.reason,
                        "sourceExhausted": exhausted,
                        "lastFrameAt": latest_frame,
                        "lastResultAt": observer.last_observed_at,
                        "at": now_str,
                        "lastHealthyAt": now_str,
                        "message": str(exc),
                    }
                )
                _reset_session_state()
                if preview_pub is not None:
                    preview_pub.clear_frame()
                if exhausted:
                    return 1
                observer.reported_first_running = False
                if is_rtsp and exc.retry_standard:
                    # Compatibility mode consumes the next retry slot, not an extra attempt.
                    standard_probe = True
                delay = (
                    _RTSP_RETRY_DELAYS[reconnect_attempts] * random.uniform(0.9, 1.0)
                    if is_rtsp
                    else 2.0**reconnect_attempts
                )
                reconnect_attempts += 1
                stop_event.wait(delay)
            finally:
                source.close()
    finally:
        try:
            if dispatch is not None:
                dispatch.close()
        finally:
            capture.close()
            if recorder is not None:
                recorder.close()
            packager.close()
            if preview_pub is not None:
                if preview_lock is not None and preview_state is not None:
                    with preview_lock:
                        preview_state["publisher"] = None
                preview_pub.close()
            if model_pool is None:
                for backend in backends.values():
                    backend.close()
    return 0
