"""Filesystem discovery for local runtime model manifests."""

from __future__ import annotations

import hashlib
import json
import logging
import re
from collections.abc import Sequence
from dataclasses import dataclass
from functools import cached_property
from pathlib import Path
from typing import Protocol

from app.model_loading.manifest import ModelManifest, load_manifest

LOG = logging.getLogger("streamfusion.runtime.models")
_MAX_MODEL_CHOICES = 65_536


class ModelResolutionLimit(ValueError):
    """Search exhausted its budget before it could prove compatibility or conflict."""


class ModelBinding(Protocol):
    scenarioCode: str
    modelCode: str | None
    parameterRevision: str | None


@dataclass(frozen=True)
class InstalledModel:
    manifest: ModelManifest
    artifact_path: Path
    sha256: str

    @cached_property
    def signature(self) -> str:
        raw = json.dumps(self.manifest.model_dump(), sort_keys=True, separators=(",", ":"))
        return hashlib.sha256(raw.encode()).hexdigest()

    def revision(self, scenario_code: str) -> str:
        return self.manifest.scenarioRevisions.get(scenario_code, "standard-1")

    def supports(self, scenario_code: str, revision: str | None) -> bool:
        if scenario_code not in self.manifest.scenarios:
            return False
        actual = self.revision(scenario_code)
        return (
            revision is None
            or revision == actual
            or (revision == "standard-1" and actual == "standard-2")
        )


def _rank(model: InstalledModel) -> tuple[str, str, str]:
    # Manifests accept free-form versions. Compare decimal segments numerically.
    version = model.manifest.version
    numeric = re.sub(r"[0-9]+", lambda m: m.group().zfill(32), version)
    return numeric, version, model.manifest.modelCode


class ModelRegistry:
    def __init__(self, models_dir: Path) -> None:
        self.models_dir = models_dir

    def scan(self) -> list[InstalledModel]:
        if not self.models_dir.is_dir():
            return []
        installed: dict[tuple[str, str], InstalledModel] = {}
        conflicts: set[tuple[str, str]] = set()
        for manifest_path in sorted(self.models_dir.rglob("manifest.json")):
            if manifest_path.is_symlink():
                continue
            try:
                manifest, artifact, sha = load_manifest(manifest_path)
            except (OSError, ValueError) as exc:
                LOG.warning("Skipping invalid model manifest path=%s error=%s", manifest_path, exc)
                continue
            key = manifest.modelCode, manifest.version
            if key in conflicts:
                continue
            model = InstalledModel(manifest, artifact, sha)
            previous = installed.setdefault(key, model)
            if previous.sha256 != sha or previous.manifest != manifest:
                del installed[key]
                conflicts.add(key)
                LOG.warning("Ignoring conflicting model modelCode=%s version=%r", *key)
        return sorted(installed.values(), key=_rank, reverse=True)

    def resolve_for_scenario(
        self,
        scenario_code: str,
        model_code: str | None = None,
        parameter_revision: str | None = None,
        *,
        snapshot: Sequence[InstalledModel] | None = None,
    ) -> InstalledModel | None:
        candidates = self.scan() if snapshot is None else snapshot
        return _preferred(
            _compatible_versions(candidates, scenario_code, model_code, parameter_revision)
        )

    def resolve_bindings(self, bindings: Sequence[ModelBinding]) -> list[InstalledModel | None]:
        # TaskSpec caps the number of bindings at 32. Keep the same depth bound
        # for callers constructing runtime requests directly.
        if len(bindings) > 32:
            raise ModelResolutionLimit("Model selection supports at most 32 bindings")
        snapshot = self.scan()
        requests = [
            (b.scenarioCode.strip(), (b.modelCode or "").strip(), b.parameterRevision)
            for b in bindings
        ]
        choices = {key: _compatible_versions(snapshot, *key) for key in dict.fromkeys(requests)}
        # Explicit codes first, then the most constrained automatic bindings.
        order = sorted(
            (key for key in choices if choices[key]),
            key=lambda k: (not k[1], len(choices[k]), k[0], k[2] or "", k[1]),
        )
        versions: dict[str, list[InstalledModel]] = {}
        selected: dict[tuple[str, str, str | None], InstalledModel] = {}
        remaining = _MAX_MODEL_CHOICES

        def choose(index: int) -> set[str] | None:
            """Return blocking codes on failure. Only revisit choices that can change them."""
            nonlocal remaining
            if index == len(order):
                return None
            key = order[index]
            blocked: set[str] = set()
            for code, candidates in choices[key].items():
                if remaining <= 0:
                    raise ModelResolutionLimit("Model selection exceeded its search budget")
                remaining -= 1
                previous = versions.get(code)
                if previous is not None:
                    # Keep all shared versions until the last binding has been assigned.
                    candidates = [m for m in previous if m.supports(key[0], key[2])]
                    if not candidates:
                        blocked.add(code)
                        continue
                versions[code] = candidates
                conflict = choose(index + 1)
                if conflict is None:
                    selected[key] = versions[code][0]
                    return None
                if previous is None:
                    del versions[code]
                else:
                    versions[code] = previous
                if code not in conflict:
                    return conflict
                blocked.update(conflict)
            return blocked

        if choose(0) is not None:
            # Preserve the conflicting candidates so callers distinguish a version
            # conflict from a missing model (None).
            return [_preferred(choices[key]) for key in requests]
        return [selected.get(key) for key in requests]


def _compatible_versions(
    snapshot: Sequence[InstalledModel], scene: str, explicit: str | None, revision: str | None
) -> dict[str, list[InstalledModel]]:
    groups: dict[str, list[InstalledModel]] = {}
    for model in snapshot:
        code = model.manifest.modelCode
        if (not explicit or code == explicit) and model.supports(scene, revision):
            groups.setdefault(code, []).append(model)
    return groups


def _preferred(groups: dict[str, list[InstalledModel]]) -> InstalledModel | None:
    best = next(iter(groups.values()), None)
    return best[0] if best else None
