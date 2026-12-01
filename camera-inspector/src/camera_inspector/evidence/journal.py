"""On-disk records and atomic writes for the local evidence queue."""

from __future__ import annotations

import os
from pathlib import Path
from typing import Literal, Self

from pydantic import AwareDatetime, BaseModel, ConfigDict, Field, ValidationError, model_validator

from camera_inspector.errors import InspectionError
from camera_inspector.evidence.model import UploadGrant

JOURNAL_FILENAME = "uploads.json"
LOCK_FILENAME = ".uploads.lock"
TEMP_FILENAME = ".uploads.json.tmp"
_MAX_JOURNAL_BYTES = 8 * 1024 * 1024


def _sync_directory(directory: Path) -> None:
    if os.name == "posix":
        descriptor = os.open(directory, os.O_RDONLY | getattr(os, "O_DIRECTORY", 0))
        try:
            os.fsync(descriptor)
        finally:
            os.close(descriptor)


def upload_binding(grant: UploadGrant) -> dict[str, str | int]:
    return {
        "evidence_id": grant.evidence_id,
        "run_id": grant.run_id,
        "assignment_epoch": grant.assignment_epoch,
        "placement_revision": grant.placement_revision,
        "instance_id": grant.instance_id,
        "scope_id": grant.scope_id,
        "bucket": grant.bucket,
        "object_key": grant.object_key,
        "endpoint_revision": grant.endpoint_revision,
        "size_bytes": grant.size_bytes,
        "content_type": grant.content_type,
        "checksum_algorithm": grant.checksum_algorithm,
        "checksum_base64": grant.checksum_base64,
    }


class SpoolEntry(BaseModel):
    model_config = ConfigDict(extra="forbid", frozen=True)

    binding: dict[str, str | int]
    trace_id: str
    filename: str
    file_identity: tuple[int, int, int, int]
    retain_until: AwareDatetime
    state: Literal[
        "READY", "IN_FLIGHT", "PUT_ACCEPTED", "NOT_SENT", "REJECTED", "UNKNOWN", "CONFIRMED"
    ] = "READY"
    local_state: Literal["PRESENT", "RELEASED", "EXPIRED", "LOST"] = "PRESENT"
    cleanup_confirmed: bool | None = None
    reason_code: str | None = None
    confirmation_id: str | None = None
    object_version: str | None = None

    @model_validator(mode="after")
    def valid_record(self) -> Self:
        text_fields = {
            "evidence_id",
            "run_id",
            "instance_id",
            "scope_id",
            "bucket",
            "object_key",
            "content_type",
            "checksum_algorithm",
            "checksum_base64",
        }
        number_fields = {
            "assignment_epoch",
            "placement_revision",
            "endpoint_revision",
            "size_bytes",
        }
        if set(self.binding) != text_fields | number_fields:
            raise ValueError("incomplete persisted upload identity")
        for name in text_fields:
            value = self.binding[name]
            if not isinstance(value, str) or not value or len(value) > 1024:
                raise ValueError("invalid persisted upload identity")
        for name in number_fields:
            value = self.binding[name]
            if type(value) is not int or value < 1:
                raise ValueError("invalid persisted upload identity")
        digest = self.binding["checksum_base64"]
        if self.binding["checksum_algorithm"] != "SHA256" or not isinstance(digest, str):
            raise ValueError("invalid persisted checksum")
        UploadGrant.sha256_digest(digest)
        if self.file_identity[2] != self.binding["size_bytes"]:
            raise ValueError("persisted file size does not match upload")
        if (
            (self.state == "READY" and self.cleanup_confirmed is not None)
            or (self.state == "IN_FLIGHT" and self.cleanup_confirmed is not False)
            or (self.state == "UNKNOWN" and self.cleanup_confirmed is None)
            or (
                self.state in {"PUT_ACCEPTED", "NOT_SENT", "REJECTED", "CONFIRMED"}
                and self.cleanup_confirmed is not True
            )
            or (self.state == "IN_FLIGHT" and self.local_state != "PRESENT")
            or (self.local_state == "RELEASED" and self.state != "CONFIRMED")
            or (self.state == "CONFIRMED" and not self.confirmation_id)
            or (self.state != "CONFIRMED" and self.confirmation_id is not None)
        ):
            raise ValueError("inconsistent persisted upload state")
        return self


class Journal(BaseModel):
    model_config = ConfigDict(extra="forbid", frozen=True)

    schema_version: Literal[1] = 1
    revision: int = Field(default=0, ge=0)
    stopped: bool = False
    drain_until: AwareDatetime | None = None
    records: dict[str, SpoolEntry] = Field(default_factory=dict, max_length=4096)


def load_journal(path: Path) -> Journal:
    if path.is_symlink() or path.stat().st_size > _MAX_JOURNAL_BYTES:
        raise InspectionError("SPOOL_JOURNAL_INVALID", 409)
    try:
        return Journal.model_validate_json(path.read_bytes())
    except (ValueError, ValidationError):
        raise InspectionError("SPOOL_JOURNAL_INVALID", 409) from None


def persist_journal(root: Path, candidate: Journal) -> bool:
    """Return whether the visible replacement was synchronized."""
    data = candidate.model_dump_json().encode("utf-8")
    if len(data) > _MAX_JOURNAL_BYTES:
        raise InspectionError("SPOOL_JOURNAL_LIMIT", 409)
    temporary = root / TEMP_FILENAME
    with temporary.open("wb") as stream:
        stream.write(data)
        stream.flush()
        os.fsync(stream.fileno())
    os.replace(temporary, root / JOURNAL_FILENAME)
    try:
        _sync_directory(root)
    except OSError:
        return False
    return True
