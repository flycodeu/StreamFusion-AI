"""Three-state helmet_missing plugin supporting explicit no_helmet and person+helmet weights."""

from __future__ import annotations

from dataclasses import dataclass

from pydantic import Field

from app.core.enums import JudgmentReasonCode, JudgmentVerdict
from app.inference.postprocessing.yolo import bbox_iou
from app.inference.types import BoundingBox, Detection, DrawPrimitive
from app.scenes.base import (
    BaseScenarioParams,
    EvaluationContext,
    PluginInitContext,
    SceneDescriptor,
    SubjectJudgment,
)
from app.scenes.roi import box_hits_regions


class HelmetParams(BaseScenarioParams):
    minHeight: int = Field(default=60, ge=16, le=4096)
    inferMissingFromPerson: bool | None = None


COLOR_COMPLIANT = (59, 130, 246)  # Blue
COLOR_VIOLATION = (220, 38, 38)  # Red
COLOR_UNDETERMINED = (245, 158, 11)  # Amber

HELMET_LABELS = frozenset({"helmet", "safety_helmet", "hardhat"})
NO_HELMET_LABELS = frozenset({"no_helmet", "no_hardhat", "head", "bare_head"})
PERSON_LABELS = frozenset({"person", "worker"})


def _head_zone(person_box: BoundingBox) -> BoundingBox:
    """Extract upper head/helmet search zone relative to person box."""
    # Aligned with legacy ai_node/ppe_evaluation.py proportions (top extension + upper 48%).
    pw = max(1.0, person_box.width)
    ph = max(1.0, person_box.height)
    return BoundingBox(
        x1=person_box.x1 - pw * 0.15,
        y1=max(0.0, person_box.y1 - ph * 0.18),
        x2=person_box.x2 + pw * 0.15,
        y2=person_box.y1 + ph * 0.50,
    )


def _intersection_over_box(head: BoundingBox, other: BoundingBox) -> float:
    if head.area <= 0.0:
        return 0.0
    ix1 = max(head.x1, other.x1)
    iy1 = max(head.y1, other.y1)
    ix2 = min(head.x2, other.x2)
    iy2 = min(head.y2, other.y2)
    iw = max(0.0, ix2 - ix1)
    ih = max(0.0, iy2 - iy1)
    return float((iw * ih) / head.area)


def _helmet_matches_person(person_box: BoundingBox, helmet_box: BoundingBox) -> float | None:
    zone = _head_zone(person_box)
    cx, cy = helmet_box.center
    if not (zone.x1 <= cx <= zone.x2 and zone.y1 <= cy <= zone.y2):
        if bbox_iou(zone, helmet_box) < 0.05:
            return None
    if person_box.area <= 0.0 or helmet_box.area <= 0.0:
        return None
    area_ratio = helmet_box.area / person_box.area
    if area_ratio < 0.005 or area_ratio > 0.35:
        return None
    # Higher score for central horizontal alignment and upper overlap.
    px_center = (person_box.x1 + person_box.x2) * 0.5
    dx_norm = abs(cx - px_center) / max(1.0, person_box.width)
    if dx_norm > 0.45:
        return None
    iou = bbox_iou(zone, helmet_box)
    return float(iou + max(0.0, 0.5 - dx_norm))


def _subject_identity(
    ctx: EvaluationContext, det_idx: int, *, prefix: str = "track"
) -> tuple[int | None, str, bool]:
    tid = ctx.track_ids.get(det_idx)
    if tid is not None:
        return tid, f"{prefix}:{tid}", True
    return None, f"untracked:{ctx.frame_index}:{det_idx}", False


@dataclass
class HelmetMissingPlugin:
    scenario_code: str = "helmet_missing"
    expected_model_code: str | None = None
    infer_missing_from_person: bool = True
    default_min_height_px: int = 60

    def evaluate(self, ctx: EvaluationContext) -> list[SubjectJudgment]:
        if ctx.inference.status != "OK":
            # Inference failure/timeout must NEVER count as absence/violation.
            return [
                SubjectJudgment(
                    subject_key=f"binding:{ctx.binding_id}",
                    verdict=JudgmentVerdict.UNDETERMINED.value,
                    reason_code=ctx.inference.status,
                    confidence=0.0,
                    bbox=BoundingBox(0.0, 0.0, float(ctx.frame_width), float(ctx.frame_height)),
                )
            ]

        min_conf = float(ctx.params.get("confidence", 0.5))
        min_height_raw = ctx.params.get("minHeight")
        min_height_px = (
            max(16, int(min_height_raw))
            if isinstance(min_height_raw, (int, float)) and not isinstance(min_height_raw, bool)
            else self.default_min_height_px
        )

        # Isolate candidates strictly by expected model_code when specified.
        raw_dets: list[tuple[int, Detection]] = []
        for idx, det in enumerate(ctx.inference.detections):
            if self.expected_model_code and det.model_code != self.expected_model_code:
                continue
            raw_dets.append((idx, det))

        explicit_negatives = [
            (idx, d)
            for idx, d in raw_dets
            if d.label.lower() in NO_HELMET_LABELS
            and d.confidence >= min_conf
            and box_hits_regions(
                d.bbox,
                ctx.regions,
                hit_rule=ctx.hit_rule,
                overlap_fraction=ctx.overlap_fraction,
                frame_width=ctx.frame_width,
                frame_height=ctx.frame_height,
            )
        ]
        helmets = [
            (idx, d)
            for idx, d in raw_dets
            if d.label.lower() in HELMET_LABELS and d.confidence >= max(0.25, min_conf * 0.65)
        ]
        persons = [
            (idx, d)
            for idx, d in raw_dets
            if d.label.lower() in PERSON_LABELS and d.confidence >= max(0.25, min_conf * 0.7)
        ]

        # Mode 1: Weight provides explicit negative class (no_helmet / head) inside ROI.
        if explicit_negatives:
            judgments: list[SubjectJudgment] = []
            for idx, det in explicit_negatives:
                _tid, subject_key, stable = _subject_identity(ctx, idx)
                if det.bbox.y1 <= 4.0:
                    judgments.append(
                        SubjectJudgment(
                            subject_key=subject_key,
                            verdict=JudgmentVerdict.UNDETERMINED.value,
                            reason_code=JudgmentReasonCode.EDGE_CLIPPED.value,
                            confidence=det.confidence,
                            bbox=det.bbox,
                            identity_stable=stable,
                        )
                    )
                    continue
                judgments.append(
                    SubjectJudgment(
                        subject_key=subject_key,
                        verdict=JudgmentVerdict.VIOLATION.value,
                        reason_code=JudgmentReasonCode.NO_HELMET_DETECTED.value,
                        detections=(det,),
                        confidence=det.confidence,
                        bbox=det.bbox,
                        overlays=(
                            DrawPrimitive(
                                kind="bbox",
                                label=f"未戴安全帽 {det.confidence:.2f}",
                                color_rgb=COLOR_VIOLATION,
                                bbox=det.bbox,
                                subject_key=subject_key,
                            ),
                        ),
                        identity_stable=stable,
                    )
                )
            for idx, det in helmets:
                if not box_hits_regions(
                    det.bbox,
                    ctx.regions,
                    hit_rule=ctx.hit_rule,
                    overlap_fraction=ctx.overlap_fraction,
                    frame_width=ctx.frame_width,
                    frame_height=ctx.frame_height,
                ):
                    continue
                _tid, subject_key, stable = _subject_identity(ctx, idx, prefix="helmet")
                judgments.append(
                    SubjectJudgment(
                        subject_key=subject_key,
                        verdict=JudgmentVerdict.COMPLIANT.value,
                        reason_code=JudgmentReasonCode.HELMET_WORN.value,
                        confidence=det.confidence,
                        bbox=det.bbox,
                        overlays=(
                            DrawPrimitive(
                                kind="bbox",
                                label=f"已戴安全帽 {det.confidence:.2f}",
                                color_rgb=COLOR_COMPLIANT,
                                bbox=det.bbox,
                                subject_key=subject_key,
                            ),
                        ),
                        identity_stable=stable,
                    )
                )
            return judgments

        # Mode 2: Person + Helmet weights with 1-to-1 attribution & visibility gating.
        roi_persons = [
            (idx, p)
            for idx, p in persons
            if box_hits_regions(
                p.bbox,
                ctx.regions,
                hit_rule=ctx.hit_rule,
                overlap_fraction=ctx.overlap_fraction,
                frame_width=ctx.frame_width,
                frame_height=ctx.frame_height,
            )
        ]

        # Enforce 1 helmet -> at most 1 person by highest geometric score.
        candidate_pairs: list[tuple[float, int, int]] = []
        for p_pos, (_p_idx, p_det) in enumerate(roi_persons):
            for h_pos, (_h_idx, h_det) in enumerate(helmets):
                score = _helmet_matches_person(p_det.bbox, h_det.bbox)
                if score is not None:
                    candidate_pairs.append((score, p_pos, h_pos))
        candidate_pairs.sort(key=lambda item: item[0], reverse=True)

        matched_helmet_for_person: dict[int, Detection] = {}
        used_helmets: set[int] = set()
        for _score, p_pos, h_pos in candidate_pairs:
            if p_pos in matched_helmet_for_person or h_pos in used_helmets:
                continue
            matched_helmet_for_person[p_pos] = helmets[h_pos][1]
            used_helmets.add(h_pos)

        results: list[SubjectJudgment] = []
        for p_pos, (det_idx, person) in enumerate(roi_persons):
            tid, subject_key, stable = _subject_identity(ctx, det_idx)
            matched_helmet = matched_helmet_for_person.get(p_pos)
            if matched_helmet is not None:
                results.append(
                    SubjectJudgment(
                        subject_key=subject_key,
                        verdict=JudgmentVerdict.COMPLIANT.value,
                        reason_code=JudgmentReasonCode.HELMET_WORN.value,
                        confidence=matched_helmet.confidence,
                        bbox=person.bbox,
                        overlays=(
                            DrawPrimitive(
                                kind="bbox",
                                label=f"正常 #{tid}" if tid is not None else "正常",
                                color_rgb=COLOR_COMPLIANT,
                                bbox=person.bbox,
                                subject_key=subject_key,
                            ),
                        ),
                        identity_stable=stable,
                    )
                )
                continue

            # Visibility gates prevent occlusion/clipping/tiny subjects from false alarming.
            if person.bbox.height < float(min_height_px):
                results.append(
                    SubjectJudgment(
                        subject_key=subject_key,
                        verdict=JudgmentVerdict.UNDETERMINED.value,
                        reason_code=JudgmentReasonCode.TOO_SMALL.value,
                        confidence=person.confidence,
                        bbox=person.bbox,
                        overlays=(
                            DrawPrimitive(
                                kind="bbox",
                                label="待判(过小)",
                                color_rgb=COLOR_UNDETERMINED,
                                bbox=person.bbox,
                                subject_key=subject_key,
                            ),
                        ),
                        identity_stable=stable,
                    )
                )
                continue

            if person.bbox.y1 <= 4.0:
                results.append(
                    SubjectJudgment(
                        subject_key=subject_key,
                        verdict=JudgmentVerdict.UNDETERMINED.value,
                        reason_code=JudgmentReasonCode.EDGE_CLIPPED.value,
                        confidence=person.confidence,
                        bbox=person.bbox,
                        overlays=(
                            DrawPrimitive(
                                kind="bbox",
                                label="待判(裁边)",
                                color_rgb=COLOR_UNDETERMINED,
                                bbox=person.bbox,
                                subject_key=subject_key,
                            ),
                        ),
                        identity_stable=stable,
                    )
                )
                continue

            head = _head_zone(person.bbox)
            occluded = any(
                other_idx != det_idx
                and _intersection_over_box(head, other_det.bbox) >= 0.45
                and other_det.bbox.y1 <= person.bbox.y1
                for other_idx, other_det in persons
            )
            if occluded:
                results.append(
                    SubjectJudgment(
                        subject_key=subject_key,
                        verdict=JudgmentVerdict.UNDETERMINED.value,
                        reason_code=JudgmentReasonCode.HEAD_OCCLUDED.value,
                        confidence=person.confidence,
                        bbox=person.bbox,
                        overlays=(
                            DrawPrimitive(
                                kind="bbox",
                                label="待判(遮挡)",
                                color_rgb=COLOR_UNDETERMINED,
                                bbox=person.bbox,
                                subject_key=subject_key,
                            ),
                        ),
                        identity_stable=stable,
                    )
                )
                continue

            if not self.infer_missing_from_person:
                results.append(
                    SubjectJudgment(
                        subject_key=subject_key,
                        verdict=JudgmentVerdict.UNDETERMINED.value,
                        reason_code=JudgmentReasonCode.NO_EXPLICIT_NO_HELMET_CLASS.value,
                        confidence=person.confidence,
                        bbox=person.bbox,
                        identity_stable=stable,
                    )
                )
                continue

            if person.confidence < min_conf:
                results.append(
                    SubjectJudgment(
                        subject_key=subject_key,
                        verdict=JudgmentVerdict.UNDETERMINED.value,
                        reason_code=JudgmentReasonCode.LOW_CONFIDENCE.value,
                        confidence=person.confidence,
                        bbox=person.bbox,
                        identity_stable=stable,
                    )
                )
                continue

            results.append(
                SubjectJudgment(
                    subject_key=subject_key,
                    verdict=JudgmentVerdict.VIOLATION.value,
                    reason_code=JudgmentReasonCode.HELMET_NOT_WORN.value,
                    detections=(person,),
                    confidence=person.confidence,
                    bbox=person.bbox,
                    overlays=(
                        DrawPrimitive(
                            kind="bbox",
                            label=(
                                f"未戴安全帽 #{tid} {person.confidence:.2f}"
                                if tid is not None
                                else f"未戴安全帽 {person.confidence:.2f}"
                            ),
                            color_rgb=COLOR_VIOLATION,
                            bbox=person.bbox,
                            subject_key=subject_key,
                        ),
                    ),
                    identity_stable=stable,
                )
            )
        return results


def _build_helmet_plugin(init_ctx: PluginInitContext) -> HelmetMissingPlugin:
    defaults = init_ctx.runtime_defaults
    infer_missing = bool(defaults.get("inferMissingFromPerson", True))
    raw_min_h = defaults.get("minPersonHeightPx", 60)
    min_h = int(raw_min_h) if isinstance(raw_min_h, (int, float)) else 60
    return HelmetMissingPlugin(
        scenario_code=init_ctx.scenario_code,
        expected_model_code=init_ctx.expected_model_code,
        infer_missing_from_person=infer_missing,
        default_min_height_px=max(16, min_h),
    )


DESCRIPTOR = SceneDescriptor(
    code="helmet_missing",
    display_name="未戴安全帽",
    tracked_labels=frozenset(PERSON_LABELS | HELMET_LABELS | NO_HELMET_LABELS),
    params_model=HelmetParams,
    factory=_build_helmet_plugin,
    requires_subject_tracking=True,
)
