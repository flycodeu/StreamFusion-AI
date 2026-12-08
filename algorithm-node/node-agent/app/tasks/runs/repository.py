"""Persistent run-tracking repository backed by Django ORM (MySQL 8)."""

from __future__ import annotations

from dataclasses import dataclass
from datetime import UTC, datetime

from app.tasks.db import db_session
from app.tasks.models import TaskRun


def _utc_now() -> str:
    return datetime.now(UTC).isoformat().replace("+00:00", "Z")


def _parse_dt(value: str | None) -> datetime:
    if not value:
        return datetime.now(UTC)
    try:
        parsed = datetime.fromisoformat(value.replace("Z", "+00:00"))
    except ValueError:
        return datetime.now(UTC)
    return parsed if parsed.tzinfo is not None else parsed.replace(tzinfo=UTC)


def _format_dt(value: datetime | None) -> str:
    if value is None:
        return _utc_now()
    dt = value.replace(tzinfo=UTC) if value.tzinfo is None else value.astimezone(UTC)
    return dt.isoformat().replace("+00:00", "Z")


@dataclass(frozen=True)
class RunRecord:
    assignment_id: str
    version: int
    task_id: str
    epoch: int
    sha256: str
    instance: str
    run_id: str
    actual_state: str
    phase: str
    worker_pid: int | None
    lease_until: str | None
    last_renewed_at: float
    reason_code: str | None
    message: str | None
    reported_running: bool
    reported_terminal: bool
    updated_at: str


class RunRepository:
    def initialize(self, instance: str) -> None:
        with db_session():
            TaskRun.objects.exclude(instance=instance).exclude(
                assignment_id__startswith="local-"
            ).delete()

    def initialize_local(self, instance: str) -> None:
        with db_session():
            TaskRun.objects.filter(assignment_id__startswith="local-").exclude(
                instance=instance
            ).delete()

    def get(self, assignment_id: str, version: int) -> RunRecord | None:
        with db_session():
            row = TaskRun.objects.filter(assignment_id=assignment_id, version=version).first()
        return self._model_to_record(row) if row is not None else None

    def upsert(self, record: RunRecord) -> None:
        updated_dt = _parse_dt(record.updated_at)
        reason = record.reason_code[:64] if record.reason_code else None
        message = record.message[:512] if record.message else None
        lease = record.lease_until[:64] if record.lease_until else None
        with db_session():
            TaskRun.objects.update_or_create(
                assignment_id=record.assignment_id,
                version=record.version,
                defaults={
                    "task_id": record.task_id,
                    "epoch": record.epoch,
                    "sha256": record.sha256,
                    "instance": record.instance,
                    "run_id": record.run_id[:128],
                    "actual_state": record.actual_state[:32],
                    "phase": record.phase[:32],
                    "worker_pid": record.worker_pid,
                    "lease_until": lease,
                    "last_renewed_at": record.last_renewed_at,
                    "reason_code": reason,
                    "message": message,
                    "reported_running": bool(record.reported_running),
                    "reported_terminal": bool(record.reported_terminal),
                    "updated_at": updated_dt,
                },
            )

    def delete(self, assignment_id: str, version: int) -> None:
        with db_session():
            TaskRun.objects.filter(assignment_id=assignment_id, version=version).delete()

    def delete_by_run_id(self, run_id: str) -> None:
        with db_session():
            TaskRun.objects.filter(run_id=run_id).delete()

    def list_by_key(self) -> dict[tuple[str, int], RunRecord]:
        with db_session():
            rows = list(TaskRun.objects.all())
        return {(row.assignment_id, int(row.version)): self._model_to_record(row) for row in rows}

    @staticmethod
    def _model_to_record(row: TaskRun) -> RunRecord:
        return RunRecord(
            assignment_id=row.assignment_id,
            version=int(row.version),
            task_id=row.task_id,
            epoch=int(row.epoch),
            sha256=row.sha256,
            instance=row.instance,
            run_id=row.run_id,
            actual_state=row.actual_state,
            phase=row.phase,
            worker_pid=int(row.worker_pid) if row.worker_pid is not None else None,
            lease_until=row.lease_until,
            last_renewed_at=float(row.last_renewed_at),
            reason_code=row.reason_code,
            message=row.message,
            reported_running=bool(row.reported_running),
            reported_terminal=bool(row.reported_terminal),
            updated_at=_format_dt(row.updated_at),
        )
