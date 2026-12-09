"""Durable destination and RUNNING acknowledgement for each platform worker."""

from __future__ import annotations

from app.config.settings import Settings
from app.event_records.models import ResultRunOrigin
from app.nodes.sources import source_key
from app.platform.task_sync.models import Assignment
from app.tasks.db import db_session


def pin_run(
    settings: Settings, instance: str, protocol: int, run_id: str, item: Assignment, camera_id: str
) -> None:
    values = {
        "source_key": source_key(settings),
        "instance": instance,
        "assignment_id": item.assignmentId,
        "task_version": item.taskVersion,
        "task_id": item.taskId,
        "camera_id": camera_id,
        "epoch": item.assignmentEpoch,
    }
    with db_session():
        row, created = ResultRunOrigin.objects.get_or_create(
            run_id=run_id,
            defaults={**values, "protocol": protocol},
        )
        if not created and any(getattr(row, k) != v for k, v in values.items()):
            raise ValueError("platform result run origin conflicts with an existing run")


def confirm_run(settings: Settings, run_id: str, item: Assignment) -> None:
    with db_session():
        ResultRunOrigin.objects.filter(
            run_id=run_id,
            source_key=source_key(settings),
            assignment_id=item.assignmentId,
            task_version=item.taskVersion,
            epoch=item.assignmentEpoch,
            running_confirmed=False,
        ).update(running_confirmed=True)
