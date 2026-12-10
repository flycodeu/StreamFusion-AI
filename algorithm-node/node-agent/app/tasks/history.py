from __future__ import annotations

import json
from datetime import UTC, datetime
from typing import Any

from django.db import DatabaseError, transaction

from app.diagnostics.logging import redact
from app.tasks.db import db_session
from app.tasks.models import TaskHistoryRecord


class HistoryConflict(ValueError):
    pass


class TaskHistory:
    def __init__(self, source: str = "") -> None:
        self.source = source

    def record(
        self,
        assignment: str,
        version: int,
        task: str,
        digest: str,
        raw: bytes,
    ) -> None:
        epoch = int(json.loads(raw)["assignmentEpoch"])
        spec_text = raw.decode("utf-8")
        with db_session(), transaction.atomic():
            obj, _ = TaskHistoryRecord.objects.get_or_create(
                source=self.source,
                assignment_id=assignment,
                version=version,
                defaults={
                    "task_id": task,
                    "epoch": epoch,
                    "digest": digest,
                    "spec": spec_text,
                    "received_at": datetime.now(UTC),
                    "state": "RECEIVED",
                    "stopped_at": None,
                },
            )
            if (obj.digest, obj.epoch, obj.stopped_at) != (digest, epoch, None):
                raise HistoryConflict("assignment history conflict")

    def stop(self, assignment: str, version: int) -> None:
        now_dt = datetime.now(UTC)
        with db_session(), transaction.atomic():
            TaskHistoryRecord.objects.filter(
                source=self.source,
                assignment_id=assignment,
                version=version,
                stopped_at__isnull=True,
            ).update(state="STOPPED", stopped_at=now_dt)
            TaskHistoryRecord.objects.filter(
                source=self.source,
                assignment_id=assignment,
                version=version,
            ).exclude(state="STOPPED").update(state="STOPPED")

    def matches(self, assignment: str, version: int, task: str, epoch: int, digest: str) -> bool:
        with db_session():
            row = (
                TaskHistoryRecord.objects.filter(
                    source=self.source,
                    assignment_id=assignment,
                    version=version,
                )
                .values_list("task_id", "epoch", "digest")
                .first()
            )
        return row is None or (str(row[0]), int(row[1]), str(row[2])) == (task, epoch, digest)

    def page(self, page: int) -> list[dict[str, Any]]:
        offset = (max(1, page) - 1) * 25
        try:
            with db_session():
                rows = list(
                    TaskHistoryRecord.objects.order_by(
                        "-received_at", "source", "assignment_id", "version"
                    )[offset : offset + 26].values(
                        "source",
                        "assignment_id",
                        "version",
                        "task_id",
                        "epoch",
                        "digest",
                        "spec",
                        "received_at",
                        "state",
                        "stopped_at",
                    )
                )
        except DatabaseError:
            return []
        return [dict(row) for row in rows]

    def spec(self, assignment: str, version: int) -> str | None:
        try:
            with db_session():
                raw_spec = (
                    TaskHistoryRecord.objects.filter(
                        source=self.source,
                        assignment_id=assignment,
                        version=version,
                    )
                    .values_list("spec", flat=True)
                    .first()
                )
        except DatabaseError:
            return None
        if raw_spec is None:
            return None
        try:
            parsed = json.loads(raw_spec)
        except ValueError:
            return redact(str(raw_spec))
        return redact(json.dumps(parsed, ensure_ascii=False, indent=2))
