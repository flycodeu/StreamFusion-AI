"""Recognize vehicle classes from detector metadata."""

from app.inference.types import DrawPrimitive
from app.scenes.base import (
    BaseScenarioParams,
    EvaluationContext,
    PluginInitContext,
    SceneDescriptor,
    SceneOutput,
    SubjectJudgment,
)
from app.scenes.roi import box_hits_regions

VEHICLE_LABELS = frozenset({"car", "truck", "bus", "motorcycle", "vehicle"})


class VehicleRecognition:
    scenario_code = "vehicle_recognition"

    def __init__(self, context: PluginInitContext) -> None:
        self.model_code = context.expected_model_code

    def evaluate(self, ctx: EvaluationContext) -> list[SubjectJudgment]:
        if ctx.inference.status != "OK":
            return []
        results: list[SubjectJudgment] = []
        confidence = float(ctx.params.get("confidence", 0.5))
        for index, det in enumerate(ctx.inference.detections):
            label = det.label.strip().lower()
            if det.model_code != self.model_code or label not in VEHICLE_LABELS:
                continue
            if det.confidence < confidence or not box_hits_regions(
                det.bbox,
                ctx.regions,
                hit_rule=ctx.hit_rule,
                overlap_fraction=ctx.overlap_fraction,
                frame_width=ctx.frame_width,
                frame_height=ctx.frame_height,
            ):
                continue
            track = ctx.track_ids.get(index)
            results.append(
                SubjectJudgment(
                    subject_key=f"vehicle:{track}" if track is not None else f"vehicle:{label}",
                    verdict="RECOGNIZED",
                    reason_code="VEHICLE_RECOGNIZED",
                    confidence=det.confidence,
                    bbox=det.bbox,
                    identity_stable=track is not None,
                    detections=(det,),
                    overlays=(
                        DrawPrimitive(
                            kind="bbox", label=label, color_rgb=(56, 189, 248), bbox=det.bbox
                        ),
                    ),
                    output=SceneOutput(data={"vehicleType": label}),
                )
            )
        return results


DESCRIPTOR = SceneDescriptor(
    code=VehicleRecognition.scenario_code,
    display_name="车辆识别",
    tracked_labels=VEHICLE_LABELS,
    params_model=BaseScenarioParams,
    factory=VehicleRecognition,
    requires_subject_tracking=True,
)
