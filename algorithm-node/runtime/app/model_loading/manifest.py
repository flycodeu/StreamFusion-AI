"""Model manifest schema and SHA-256 verification."""

from __future__ import annotations

import hashlib
import json
import threading
from pathlib import Path
from typing import Literal

from pydantic import BaseModel, ConfigDict, Field, field_validator

_SHA256_CACHE: dict[tuple[str, int, int], str] = {}
_SHA256_LOCK = threading.Lock()
_MAX_SHA256_CACHE = 256


class ModelManifest(BaseModel):
    model_config = ConfigDict(extra="forbid")

    modelCode: str = Field(pattern=r"^[a-zA-Z0-9_.-]{1,64}$")
    name: str = Field(min_length=1, max_length=96)
    version: str = Field(default="1.0.0", min_length=1, max_length=32)
    architecture: Literal["yolo"] = "yolo"
    artifactPath: str = Field(min_length=1, max_length=512)
    sha256: str | None = Field(default=None, pattern=r"^[a-f0-9]{64}$")
    inputWidth: int = Field(default=960, ge=32, le=4096)
    inputHeight: int = Field(default=960, ge=32, le=4096)
    colorSpace: Literal["RGB", "BGR"] = "RGB"
    normalizeScale: float = Field(default=1.0 / 255.0, gt=0.0, le=1.0)
    letterbox: bool = True
    iouThreshold: float = Field(default=0.45, gt=0.0, lt=1.0)
    labels: dict[int, str]
    scenarios: list[str] = Field(min_length=1, max_length=32)
    scenarioRevisions: dict[str, Literal["standard-1", "standard-2", "none-1"]] = Field(
        default_factory=dict
    )

    @field_validator("name")
    @classmethod
    def nonblank_name(cls, value: str) -> str:
        if not value.strip():
            raise ValueError("model name must not be blank")
        return value.strip()

    @field_validator("labels")
    @classmethod
    def valid_labels(cls, value: dict[int, str]) -> dict[int, str]:
        if not value:
            raise ValueError("manifest labels must not be empty")
        return {int(k): str(v).strip() for k, v in value.items() if str(v).strip()}


def file_sha256(path: Path) -> str:
    digest = hashlib.sha256()
    with path.open("rb") as handle:
        while chunk := handle.read(1024 * 1024):
            digest.update(chunk)
    return digest.hexdigest()


def _cached_file_sha256(path: Path) -> str:
    resolved = path.resolve()
    stat = resolved.stat()
    key = (str(resolved), int(stat.st_mtime_ns), int(stat.st_size))
    with _SHA256_LOCK:
        cached = _SHA256_CACHE.get(key)
        if cached is not None:
            return cached
    digest = file_sha256(resolved)
    with _SHA256_LOCK:
        if len(_SHA256_CACHE) >= _MAX_SHA256_CACHE:
            _SHA256_CACHE.pop(next(iter(_SHA256_CACHE)), None)
        _SHA256_CACHE[key] = digest
    return digest


def load_manifest(manifest_path: Path) -> tuple[ModelManifest, Path, str]:
    raw = json.loads(manifest_path.read_text(encoding="utf-8"))
    manifest = ModelManifest.model_validate(raw)
    artifact = Path(manifest.artifactPath)
    if artifact.is_symlink():
        raise ValueError(f"symlink model artifact forbidden: {manifest.artifactPath}")
    if not artifact.is_absolute():
        resolved = (manifest_path.parent / artifact).resolve()
        root = manifest_path.parent.resolve()
        if not resolved.is_relative_to(root):
            raise ValueError(f"artifact path escapes manifest directory: {manifest.artifactPath}")
    else:
        resolved = artifact.resolve()
    if resolved.is_symlink():
        raise ValueError(f"resolved symlink model artifact forbidden: {resolved}")
    if not resolved.is_file():
        raise FileNotFoundError(f"model artifact missing: {resolved}")
    actual_sha = _cached_file_sha256(resolved)
    if manifest.sha256 is not None and actual_sha != manifest.sha256:
        raise ValueError(
            f"model digest mismatch for {manifest.modelCode}: "
            f"expected {manifest.sha256}, got {actual_sha}"
        )
    return manifest, resolved, actual_sha
