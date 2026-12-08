"""Filesystem discovery for local runtime model manifests."""

from __future__ import annotations

import logging
from dataclasses import dataclass
from pathlib import Path

from app.model_loading.manifest import ModelManifest, load_manifest

LOG = logging.getLogger("streamfusion.runtime.models")


@dataclass(frozen=True)
class InstalledModel:
    manifest: ModelManifest
    artifact_path: Path
    sha256: str


class ModelRegistry:
    def __init__(self, models_dir: Path) -> None:
        self.models_dir = models_dir

    def scan(self) -> list[InstalledModel]:
        if not self.models_dir.is_dir():
            return []
        installed: list[InstalledModel] = []
        for manifest_path in sorted(self.models_dir.rglob("manifest.json")):
            if manifest_path.is_symlink():
                continue
            try:
                manifest, artifact, sha = load_manifest(manifest_path)
            except (OSError, ValueError) as exc:
                LOG.warning("Skipping invalid model manifest path=%s error=%s", manifest_path, exc)
                continue
            installed.append(InstalledModel(manifest=manifest, artifact_path=artifact, sha256=sha))
        return installed

    def resolve_for_scenario(
        self, scenario_code: str, model_code: str | None = None
    ) -> InstalledModel | None:
        matches = [m for m in self.scan() if scenario_code in m.manifest.scenarios]
        if model_code:
            matches = [m for m in matches if m.manifest.modelCode == model_code]
        if not matches:
            return None
        matches.sort(key=lambda item: (item.manifest.version, item.manifest.modelCode))
        return matches[-1]
