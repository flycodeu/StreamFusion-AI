"""Worker binding validation, model/plugin loading, and preview publisher setup."""

from __future__ import annotations

import sys
import threading
from collections.abc import Callable
from dataclasses import dataclass
from functools import partial
from pathlib import Path
from typing import TYPE_CHECKING, Any

from app.core.enums import RunState, SpecFailureCode
from app.core.time_utils import utc_now_iso
from app.worker.spec_models import ParsedTaskSpec, ResolutionModel

if TYPE_CHECKING:
    import numpy as np
    from numpy.typing import NDArray

    from app.events.engine import EvidencePolicy
    from app.inference.backends.base import DetectorBackend
    from app.model_loading.registry import InstalledModel
    from app.preview import PreviewPublisher
    from app.scenes.base import ScenarioPlugin
    from app.worker.model_pool import ModelPool
    from app.worker.spec_models import ScenarioBindingSpec


class SpecValidationFailed(Exception):
    def __init__(self, reason_code: SpecFailureCode | str, message: str) -> None:
        super().__init__(message)
        self.reason_code = str(reason_code)
        self.message = message


def emit_spec_error(
    emit_fn: Callable[[dict[str, Any]], None],
    reason_code: SpecFailureCode | str,
    message: str,
) -> int:
    code = str(reason_code)
    emit_fn(
        {
            "type": "status",
            "state": RunState.PREPARING.value,
            "phase": code,
            "reasonCode": code,
            "message": message,
            "at": utc_now_iso(),
        }
    )
    sys.stderr.write(f"{code}: {message}\n")
    return 2


@dataclass(frozen=True, slots=True)
class PreparedBinding:
    binding_id: str
    scenario_code: str
    model_key: str
    infer_fps: float
    track_fps: float
    params: dict[str, Any]
    hit_rule: str
    overlap_fraction: float | None
    regions: list[dict[str, Any]]
    evidence_policy: EvidencePolicy


def resize_for_inference(
    rgb: NDArray[np.uint8],
    target: object,
) -> NDArray[np.uint8]:
    """Resize decoded RGB frame to target inferenceResolution when valid and needed."""
    if isinstance(target, ResolutionModel):
        tw, th = target.width, target.height
    elif isinstance(target, dict):
        raw_w, raw_h = target.get("width"), target.get("height")
        if (
            not isinstance(raw_w, int)
            or isinstance(raw_w, bool)
            or not isinstance(raw_h, int)
            or isinstance(raw_h, bool)
            or not (160 <= raw_w <= 7680)
            or not (90 <= raw_h <= 4320)
        ):
            return rgb
        tw, th = raw_w, raw_h
    else:
        return rgb
    if int(rgb.shape[1]) == tw and int(rgb.shape[0]) == th:
        return rgb
    import numpy as np
    from PIL import Image

    resized = Image.fromarray(rgb).resize((tw, th), Image.Resampling.BILINEAR)
    return np.asarray(resized, dtype=np.uint8)


def prepare_bindings(
    *,
    parsed_spec: ParsedTaskSpec,
    cfg: dict[str, Any],
    model_pool: ModelPool | None = None,
    run_id: str = "",
) -> tuple[
    dict[str, PreparedBinding],
    dict[str, ScenarioPlugin],
    dict[str, DetectorBackend],
    dict[str, frozenset[str]],
]:
    from app.events.engine import EvidencePolicy
    from app.inference.backends.onnx import OnnxDetectorBackend
    from app.model_loading.registry import ModelRegistry
    from app.scenes.registry import (
        create_scene_plugin,
        supported_scenario_codes,
        tracked_labels_for_scenario,
        validate_scenario_params,
    )

    models_dir_raw = cfg.get("modelsDir")
    if not isinstance(models_dir_raw, str) or not models_dir_raw.strip():
        raise SpecValidationFailed(SpecFailureCode.INVALID_SPEC, "runtimeConfig.modelsDir missing")
    registry = ModelRegistry(Path(models_dir_raw))
    supported_codes = supported_scenario_codes()

    if not parsed_spec.scenarios:
        raise SpecValidationFailed(
            SpecFailureCode.INVALID_SPEC, "task spec requires at least one scenario"
        )

    seen_ids: set[str] = set()
    resolved_items: list[tuple[str, ScenarioBindingSpec, InstalledModel]] = []
    selected_models: dict[str, InstalledModel] = {}
    models = registry.resolve_bindings(parsed_spec.scenarios)
    for idx, (scene, installed) in enumerate(zip(parsed_spec.scenarios, models, strict=True), 1):
        binding_id = scene.binding_id(idx)
        if binding_id in seen_ids:
            raise SpecValidationFailed(
                SpecFailureCode.DUPLICATE_BINDING_ID,
                f"duplicate taskScenarioId: {binding_id}",
            )
        seen_ids.add(binding_id)

        code = scene.scenarioCode.strip()
        if code not in supported_codes:
            raise SpecValidationFailed(
                SpecFailureCode.PLUGIN_MISSING,
                f"unsupported scenarioCode '{code}' on binding '{binding_id}'",
            )
        if installed is None:
            raise SpecValidationFailed(
                SpecFailureCode.MODEL_MISSING,
                f"no installed model for scenario '{code}' "
                f"(modelCode={scene.modelCode or 'auto'}, "
                f"revision={scene.parameterRevision or 'auto'}) on binding '{binding_id}'",
            )
        previous = selected_models.setdefault(installed.manifest.modelCode, installed)
        if previous.sha256 != installed.sha256 or previous.manifest != installed.manifest:
            raise SpecValidationFailed(
                SpecFailureCode.MODEL_MISSING,
                "conflicting model versions for the same model code",
            )
        resolved_items.append((binding_id, scene, installed))

    if "pinnedModels" in cfg:
        resolved = {code: model.sha256 for code, model in selected_models.items()}
        signatures = {code: model.signature for code, model in selected_models.items()}
        if (
            cfg["pinnedModels"] != resolved
            or cfg.get("pinnedModelSignatures", signatures) != signatures
        ):
            raise SpecValidationFailed(
                SpecFailureCode.MODEL_MISSING, "installed model changed after admission"
            )

    device_pref = str(cfg.get("inferenceDevice") or "auto")
    if device_pref not in {"auto", "cuda", "cpu"}:
        device_pref = "auto"
    raw_intra = cfg.get("onnxIntraThreads", 0)
    intra_threads = (
        max(0, min(64, int(raw_intra)))
        if isinstance(raw_intra, (int, float)) and not isinstance(raw_intra, bool)
        else 0
    )
    raw_inter = cfg.get("onnxInterThreads", 1)
    inter_threads = (
        max(1, min(16, int(raw_inter)))
        if isinstance(raw_inter, (int, float)) and not isinstance(raw_inter, bool)
        else 1
    )

    raw_plugin_defaults = cfg.get("pluginDefaults")
    plugin_defaults_map: dict[str, dict[str, Any]] = (
        {str(k): v for k, v in raw_plugin_defaults.items() if isinstance(v, dict)}
        if isinstance(raw_plugin_defaults, dict)
        else {}
    )
    if "helmet_missing" not in plugin_defaults_map and (
        "helmetInferMissingFromPerson" in cfg or "helmetMinPersonHeightPx" in cfg
    ):
        plugin_defaults_map["helmet_missing"] = {
            "inferMissingFromPerson": cfg.get("helmetInferMissingFromPerson", True),
            "minPersonHeightPx": cfg.get("helmetMinPersonHeightPx", 60),
        }

    backends: dict[str, DetectorBackend] = {}
    bindings: dict[str, PreparedBinding] = {}
    plugins: dict[str, ScenarioPlugin] = {}
    labels_acc: dict[str, set[str]] = {}

    for binding_id, scene, installed in resolved_items:
        code = scene.scenarioCode.strip()
        try:
            validated_params = validate_scenario_params(code, scene.params)
        except ValueError as exc:
            raise SpecValidationFailed(
                SpecFailureCode.INVALID_SPEC,
                f"invalid scenario params on binding '{binding_id}': {exc}",
            ) from None

        model_key = f"{installed.manifest.modelCode}:{installed.sha256}"

        policy = EvidencePolicy(
            save_raw_image=scene.evidence.saveRawImage,
            save_annotated_image=scene.evidence.saveAnnotatedImage,
            pre_record_seconds=scene.evidence.preRecordSeconds,
            post_record_seconds=scene.evidence.postRecordSeconds,
            recording_authorized=parsed_spec.sourceOrigin == "PLATFORM"
            and parsed_spec.schemaVersion == "2.2"
            and scene.evidence.recordingAuthorized,
        )
        bindings[binding_id] = PreparedBinding(
            binding_id=binding_id,
            scenario_code=code,
            model_key=model_key,
            infer_fps=scene.inferFps,
            track_fps=scene.trackFps,
            params=validated_params,
            hit_rule=scene.hitRule,
            overlap_fraction=scene.overlapFraction,
            regions=list(scene.regions),
            evidence_policy=policy,
        )
        plugins[binding_id] = create_scene_plugin(
            code,
            expected_model_code=installed.manifest.modelCode,
            runtime_defaults=plugin_defaults_map.get(code),
            params=validated_params,
        )
        labels_acc.setdefault(model_key, set()).update(tracked_labels_for_scenario(code))

    # Validate every binding and plugin before taking the first expensive model reference.
    try:
        for model_code, installed in selected_models.items():
            key = f"{model_code}:{installed.sha256}"
            create = partial(
                OnnxDetectorBackend,
                installed.manifest,
                installed.artifact_path,
                installed.sha256,
                device_preference=device_pref,  # type: ignore[arg-type]
                intra_threads=intra_threads,
                inter_threads=inter_threads,
            )
            if model_pool is not None:
                signature = (
                    installed.signature,
                    device_pref,
                    str(intra_threads),
                    str(inter_threads),
                )
                backends[key] = model_pool.acquire(run_id, key, signature, create)
            else:
                backend: DetectorBackend = create()
                backends[key] = backend
                backend.load()
                backend.warmup()
    except Exception:
        if model_pool is not None:
            model_pool.release(run_id)
        else:
            for backend in backends.values():
                backend.close()
        raise

    tracked_labels_by_model = {mkey: frozenset(lbls) for mkey, lbls in labels_acc.items()}
    return bindings, plugins, backends, tracked_labels_by_model


def build_preview_publisher(
    *,
    run_id: str,
    parsed_spec: ParsedTaskSpec,
    cfg: dict[str, Any],
    preview_lock: threading.Lock | None,
    preview_state: dict[str, Any] | None,
) -> PreviewPublisher | None:
    from app.preview import PreviewPublisher

    preview_cfg = parsed_spec.preview_config()
    if preview_cfg.annotatedMode == "OFF":
        return None

    push_base_raw = cfg.get("previewPushBaseUrl")
    ffmpeg_bin_raw = cfg.get("ffmpegBin")
    preview_pub = PreviewPublisher(
        run_id=run_id,
        mode=preview_cfg.annotatedMode,
        width=preview_cfg.width,
        height=preview_cfg.height,
        output_fps=preview_cfg.outputFps,
        raw_enabled=preview_cfg.rawEnabled,
        push_base_url=str(push_base_raw) if isinstance(push_base_raw, str) else None,
        ffmpeg_bin=str(ffmpeg_bin_raw) if isinstance(ffmpeg_bin_raw, str) else None,
    )
    if preview_lock is not None and preview_state is not None:
        with preview_lock:
            preview_state["publisher"] = preview_pub
            initial_override = preview_state.get("enabled")
            override_push = preview_state.get("pushBaseUrl")
            override_ffmpeg = preview_state.get("ffmpegBin")
        if isinstance(initial_override, bool):
            preview_pub.set_enabled(
                initial_override,
                push_base_url=override_push if isinstance(override_push, str) else None,
                ffmpeg_bin=override_ffmpeg if isinstance(override_ffmpeg, str) else None,
            )
    return preview_pub
