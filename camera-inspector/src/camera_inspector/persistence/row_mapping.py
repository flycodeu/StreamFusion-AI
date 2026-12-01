"""Convert immutable database rows into inspection protocol models."""

from datetime import UTC, datetime

from pydantic import ValidationError

from camera_inspector.errors import InspectionError
from camera_inspector.persistence.db import Row
from camera_inspector.types import ControlSnapshot, JobSpec, RunLease


def utc(value: datetime) -> datetime:
    return value.replace(tzinfo=UTC) if value.tzinfo is None else value.astimezone(UTC)


def control_snapshot(row: Row) -> ControlSnapshot:
    return ControlSnapshot(
        control_id=row["control_id"],
        control_seq=row["control_seq"],
        plan_id=row["plan_id"],
        node_id=row["node_id"],
        target_boot_id=row["target_boot_id"],
        desired_state=row["desired_state"],
        expires_at=utc(row["expires_at"]),
        accepted_seq=row["accepted_seq"],
        observed_state=row["observed_state"],
        reason_code=row["reason_code"],
    )


def job_spec(row: Row) -> JobSpec:
    try:
        job = JobSpec.model_validate_json(row["spec_json"])
    except ValidationError:
        raise InspectionError("INVALID_JOB_SNAPSHOT", 422) from None
    if "spec_digest" in row and (
        row["spec_digest"] != job.digest()
        or row["job_id"] != job.job_id
        or row["plan_id"] != job.plan_id
        or utc(row["due_at"]) != job.due_at
        or utc(row["latest_start_at"]) != job.latest_start_at
        or utc(row["deadline_at"]) != job.deadline_at
    ):
        raise InspectionError("JOB_SNAPSHOT_CONFLICT", 409)
    return job


def run_lease(row: Row) -> RunLease:
    return RunLease(
        run_id=row["run_id"],
        assignment_epoch=row["assignment_epoch"],
        claim_request_id=row["claim_request_id"],
        control_id=row["control_id"],
        control_seq=row["control_seq"],
        node_id=row["node_id"],
        boot_id=row["boot_id"],
        lease_expires_at=utc(row["lease_expires_at"]),
        job=job_spec(row),
        trace_id=row["trace_id"],
    )
