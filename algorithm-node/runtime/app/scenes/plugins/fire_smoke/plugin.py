"""Three-state fire/smoke scenario plugin (fire_detect, smoke_detect, fire_smoke)."""

from __future__ import annotations

from dataclasses import dataclass

from pydantic import Field

from app.core.enums import JudgmentReasonCode, JudgmentVerdict
from app.inference.types import BoundingBox, Detection, DrawPrimitive
from app.scenes.base import (
    BaseScenarioParams,
    EvaluationContext,
    PluginInitContext,
    SceneDescriptor,
    SubjectJudgment,
)
from app.scenes.roi import box_hits_regions


class FireSmokeParams(BaseScenarioParams):
    minBoxPx: int = Field(default=16, ge=8, le=4096)


COLOR_FIRE = (239, 68, 68)  # Red
COLOR_SMOKE = (245, 158, 11)  # Orange

FIRE_LABELS = frozenset({"fire", "flame"})
SMOKE_LABELS = frozenset({"smoke"})

_TARGETS_BY_SCENARIO: dict[str, tuple[str, ...]] = {
    "fire_detect": ("fire",),
    "smoke_detect": ("smoke",),
    "fire_smoke": ("fire", "smoke"),
}

_CATEGORY_META: dict[str, tuple[str, str, tuple[int, int, int]]] = {
    "fire": (JudgmentReasonCode.FIRE_DETECTED.value, "火焰", COLOR_FIRE),
    "smoke": (JudgmentReasonCode.SMOKE_DETECTED.value, "烟雾", COLOR_SMOKE),
}


def _canonical_category(label: str) -> str | None:
    norm = label.strip().lower()
    if norm in FIRE_LABELS:
        return "fire"
    if norm in SMOKE_LABELS:
        return "smoke"
    return None


@dataclass
class FireSmokePlugin:
    scenario_code: str = "fire_detect"
    expected_model_code: str | None = None
    default_min_box_px: int = 16

    def __post_init__(self) -> None:
        if self.scenario_code not in _TARGETS_BY_SCENARIO:
            raise ValueError(f"unsupported fire/smoke scenario_code: {self.scenario_code}")

    def evaluate(self, ctx: EvaluationContext) -> list[SubjectJudgment]:
        if ctx.inference.status != "OK":
            # Inference failure/timeout must never be interpreted as compliant or alarming.
            return [
                SubjectJudgment(
                    subject_key=f"binding:{ctx.binding_id}",
                    verdict=JudgmentVerdict.UNDETERMINED.value,
                    reason_code=f"INFERENCE_{ctx.inference.status}",
                    confidence=0.0,
                    bbox=BoundingBox(0.0, 0.0, float(ctx.frame_width), float(ctx.frame_height)),
                )
            ]

        targets = _TARGETS_BY_SCENARIO.get(self.scenario_code)
        if not targets:
            raise ValueError(f"unsupported fire/smoke scenario_code: {self.scenario_code}")

        min_conf = float(ctx.params.get("confidence", 0.45))
        min_box_raw = ctx.params.get("minBoxPx")
        min_box_px = (
            max(8, int(min_box_raw))
            if isinstance(min_box_raw, (int, float)) and not isinstance(min_box_raw, bool)
            else self.default_min_box_px
        )

        grouped: dict[str, list[Detection]] = {cat: [] for cat in targets}
        for det in ctx.inference.detections:
            if self.expected_model_code and det.model_code != self.expected_model_code:
                continue
            category = _canonical_category(det.label)
            if category is None or category not in grouped:
                continue
            if det.confidence < min_conf:
                continue
            if not box_hits_regions(
                det.bbox,
                ctx.regions,
                hit_rule=ctx.hit_rule,
                overlap_fraction=ctx.overlap_fraction,
                frame_width=ctx.frame_width,
                frame_height=ctx.frame_height,
            ):
                continue
            grouped[category].append(det)

        judgments: list[SubjectJudgment] = []
        frame_box = BoundingBox(0.0, 0.0, float(ctx.frame_width), float(ctx.frame_height))
        for category in targets:
            subject_key = f"label:{category}"
            hits = grouped[category]
            qualified = [d for d in hits if max(d.bbox.width, d.bbox.height) >= float(min_box_px)]
            if qualified:
                qualified.sort(key=lambda d: d.confidence, reverse=True)
                best = qualified[0]
                reason_code, zh_name, color_rgb = _CATEGORY_META[category]
                overlays = tuple(
                    DrawPrimitive(
                        kind="bbox",
                        label=f"{zh_name} {det.confidence:.2f}",
                        color_rgb=color_rgb,
                        bbox=det.bbox,
                        subject_key=subject_key,
                    )
                    for det in qualified
                )
                judgments.append(
                    SubjectJudgment(
                        subject_key=subject_key,
                        verdict=JudgmentVerdict.VIOLATION.value,
                        reason_code=reason_code,
                        confidence=best.confidence,
                        bbox=best.bbox,
                        overlays=overlays,
                        detections=tuple(qualified),
                    )
                )
                continue

            if hits:
                best_small = max(hits, key=lambda d: d.confidence)
                judgments.append(
                    SubjectJudgment(
                        subject_key=subject_key,
                        verdict=JudgmentVerdict.UNDETERMINED.value,
                        reason_code=JudgmentReasonCode.TOO_SMALL.value,
                        confidence=best_small.confidence,
                        bbox=best_small.bbox,
                    )
                )
                continue

            judgments.append(
                SubjectJudgment(
                    subject_key=subject_key,
                    verdict=JudgmentVerdict.COMPLIANT.value,
                    reason_code=JudgmentReasonCode.CLEAR.value,
                    confidence=0.0,
                    bbox=frame_box,
                )
            )
        return judgments


def _build_fire_smoke_plugin(init_ctx: PluginInitContext) -> FireSmokePlugin:
    return FireSmokePlugin(
        scenario_code=init_ctx.scenario_code,
        expected_model_code=init_ctx.expected_model_code,
    )


DESCRIPTORS: tuple[SceneDescriptor, ...] = (
    SceneDescriptor(
        code="fire_detect",
        display_name="火焰检测",
        tracked_labels=FIRE_LABELS,
        params_model=FireSmokeParams,
        factory=_build_fire_smoke_plugin,
    ),
    SceneDescriptor(
        code="smoke_detect",
        display_name="烟雾检测",
        tracked_labels=SMOKE_LABELS,
        params_model=FireSmokeParams,
        factory=_build_fire_smoke_plugin,
    ),
    SceneDescriptor(
        code="fire_smoke",
        display_name="烟火检测",
        tracked_labels=frozenset(FIRE_LABELS | SMOKE_LABELS),
        params_model=FireSmokeParams,
        factory=_build_fire_smoke_plugin,
    ),
)
