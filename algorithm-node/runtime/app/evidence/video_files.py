"""The clip and its final manifest have a single commit point per event."""

from __future__ import annotations

import hashlib
import json
import logging
from collections.abc import Callable
from pathlib import Path
from typing import Any
from uuid import NAMESPACE_URL, uuid5

from app.evidence.recorder import missing_clip

LOG = logging.getLogger(__name__)


def clip_path(manifest: Path) -> Path:
    # Derive the reserved path even after a crash between MP4 and manifest replacement.
    return manifest.with_name(f"{uuid5(NAMESPACE_URL, 'alarm-video/' + manifest.parent.name)}.mp4")


def finalize_video(
    manifest: Path,
    delivery: dict[str, Any],
    info: dict[str, Any],
    data: bytes | None,
    write: Callable[[Path, bytes], None],
) -> dict[str, Any]:
    path = clip_path(manifest)
    final = {**delivery, "video": {**info, "evidenceId": path.stem}}
    final.pop("videoPending", None)
    try:
        if data is not None:
            write(path, data)
            final["video"].update(
                path=str(path), sizeBytes=len(data), sha256=hashlib.sha256(data).hexdigest()
            )
        write(manifest, json.dumps(final).encode())
    except OSError:
        final["video"] = {**missing_clip("VIDEO_STAGING_FAILED"), "evidenceId": path.stem}
        try:
            path.unlink(missing_ok=True)
            write(manifest, json.dumps(final).encode())
        except OSError:
            LOG.warning(
                "Cannot persist clip receipt eventId=%s runId=%s",
                delivery["eventId"],
                delivery["runId"],
            )
    return final
