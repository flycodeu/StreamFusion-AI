"""Central self-describing scenario descriptor and plugin dispatch registry."""

from __future__ import annotations

from collections.abc import Mapping
from typing import Any

from app.scenes.base import PluginInitContext, ScenarioPlugin, SceneDescriptor
from app.scenes.plugins.fire_smoke.plugin import DESCRIPTORS as FIRE_SMOKE_DESCRIPTORS
from app.scenes.plugins.helmet_missing.plugin import DESCRIPTOR as HELMET_DESCRIPTOR
from app.scenes.plugins.vehicle import DESCRIPTOR as VEHICLE_DESCRIPTOR

_SCENARIO_REGISTRY: dict[str, SceneDescriptor] = {}


def register_descriptor(descriptor: SceneDescriptor) -> None:
    _SCENARIO_REGISTRY[descriptor.code] = descriptor


for _desc in (HELMET_DESCRIPTOR, *FIRE_SMOKE_DESCRIPTORS, VEHICLE_DESCRIPTOR):
    register_descriptor(_desc)


def get_descriptor(scenario_code: str) -> SceneDescriptor | None:
    return _SCENARIO_REGISTRY.get(scenario_code)


def list_descriptors() -> tuple[SceneDescriptor, ...]:
    return tuple(_SCENARIO_REGISTRY.values())


def supported_scenario_codes() -> frozenset[str]:
    return frozenset(_SCENARIO_REGISTRY)


def tracked_labels_for_scenario(scenario_code: str) -> frozenset[str]:
    entry = _SCENARIO_REGISTRY.get(scenario_code)
    return entry.tracked_labels if entry is not None else frozenset()


def requires_subject_tracking(scenario_code: str) -> bool:
    entry = _SCENARIO_REGISTRY.get(scenario_code)
    return bool(entry.requires_subject_tracking) if entry is not None else False


def validate_scenario_params(scenario_code: str, raw_params: Mapping[str, Any]) -> dict[str, Any]:
    """Validate and normalize binding params using the plugin's declared Pydantic schema."""
    entry = _SCENARIO_REGISTRY.get(scenario_code)
    if entry is None:
        raise ValueError(f"unsupported scenarioCode: {scenario_code}")
    validated = entry.params_model.model_validate(dict(raw_params))
    return validated.model_dump()


def create_scene_plugin(
    scenario_code: str,
    *,
    expected_model_code: str,
    runtime_defaults: Mapping[str, Any] | None = None,
    params: Mapping[str, Any] | None = None,
) -> ScenarioPlugin:
    entry = _SCENARIO_REGISTRY.get(scenario_code)
    if entry is None:
        raise ValueError(f"unsupported scenarioCode: {scenario_code}")
    init_ctx = PluginInitContext(
        scenario_code=scenario_code,
        expected_model_code=expected_model_code,
        runtime_defaults=runtime_defaults or {},
        params=params or {},
    )
    return entry.factory(init_ctx)
