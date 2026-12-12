from __future__ import annotations

import json
from datetime import datetime
from typing import Any

from django.db import DatabaseError, transaction

from app.core.enums import RunPhase, RunState
from app.diagnostics.logging import redact
from app.tasks.db import db_session
from app.tasks.history import TaskHistory
from app.tasks.models import TaskConfig, TaskRun
from app.tasks.runs.repository import RunRepository


def _redact_obj(value: Any) -> Any:
    if isinstance(value, str):
        return redact(value)
    if isinstance(value, dict):
        return {k: _redact_obj(v) for k, v in value.items()}
    if isinstance(value, list):
        return [_redact_obj(item) for item in value]
    return value


def _label(*values: object) -> str:
    return next((v.strip() for v in values if isinstance(v, str) and v.strip()), "")


def _format_iso_tz(value: str | None, log_timezone: str) -> str | None:
    if not value:
        return None
    try:
        tz = datetime.strptime(log_timezone, "%z").tzinfo
        parsed = datetime.fromisoformat(value.replace("Z", "+00:00"))
        if parsed.tzinfo is None or tz is None:
            return value
        return parsed.astimezone(tz).strftime("%Y-%m-%d %H:%M:%S")
    except ValueError:
        return value


class TaskInbox:
    def __init__(self, source: str | None = None) -> None:
        self.history = TaskHistory(source) if source else None

    def initialize(self, instance: str) -> None:
        with db_session():
            # Successful registration fences all previous instances of this node.
            TaskConfig.objects.exclude(instance=instance).delete()

    def digest(self, assignment_id: str, version: int) -> str | None:
        with db_session():
            digest = (
                TaskConfig.objects.filter(assignment_id=assignment_id, version=version)
                .values_list("digest", flat=True)
                .first()
            )
        return str(digest) if digest is not None else None

    def get_spec(self, assignment_id: str, version: int) -> bytes | None:
        try:
            with db_session():
                raw = (
                    TaskConfig.objects.filter(assignment_id=assignment_id, version=version)
                    .values_list("spec", flat=True)
                    .first()
                )
        except DatabaseError:
            return None
        if raw is None:
            return None
        return raw.encode("utf-8") if isinstance(raw, str) else bytes(raw)

    def store(
        self, assignment_id: str, version: int, task_id: str, instance: str, digest: str, raw: bytes
    ) -> None:
        spec_text = raw.decode("utf-8")
        with db_session(), transaction.atomic():
            if self.history:
                self.history.record(assignment_id, version, task_id, digest, raw)
            TaskConfig.objects.create(
                assignment_id=assignment_id,
                version=version,
                task_id=task_id,
                instance=instance,
                digest=digest,
                spec=spec_text,
            )

    def discard(self, assignment_id: str, version: int) -> None:
        with db_session(), transaction.atomic():
            if self.history:
                self.history.stop(assignment_id, version)
            TaskConfig.objects.filter(assignment_id=assignment_id, version=version).delete()

    def has_assignment(self, assignment_id: str) -> bool:
        with db_session():
            return TaskConfig.objects.filter(assignment_id=assignment_id).exists()

    def list_keys(self) -> list[tuple[str, int]]:
        try:
            with db_session():
                return [
                    (str(assignment_id), int(version))
                    for assignment_id, version in TaskConfig.objects.values_list(
                        "assignment_id", "version"
                    )
                ]
        except DatabaseError:
            return []

    def reserved_assignments(self) -> set[str]:
        with db_session():
            configs = list(TaskConfig.objects.values_list("assignment_id", "version"))
            if not configs:
                return set()
            failed_keys = set(
                TaskRun.objects.filter(actual_state=RunState.FAILED).values_list(
                    "assignment_id", "version"
                )
            )
            return {aid for aid, ver in configs if (aid, ver) not in failed_keys}

    def count_configs(self) -> int:
        try:
            return len(self.reserved_assignments())
        except DatabaseError:
            return 0

    def list_configs(self, log_timezone: str = "+08:00") -> list[dict[str, Any]]:
        try:
            with db_session():
                rows = list(
                    TaskConfig.objects.order_by("assignment_id", "-version").values(
                        "assignment_id", "version", "task_id", "instance", "digest", "spec"
                    )
                )
            run_map = RunRepository().list_by_key()
        except DatabaseError:
            return []

        items: list[dict[str, Any]] = []
        for row in rows:
            assignment_id = str(row["assignment_id"])
            version = int(row["version"])
            task_id = str(row["task_id"])
            instance = str(row["instance"])
            digest_str = str(row["digest"])
            raw_text = str(row["spec"])
            try:
                parsed: Any = json.loads(raw_text)
            except ValueError:
                parsed = {"raw": raw_text}
            safe_spec = _redact_obj(parsed)
            task_name = task_id
            scenario = "—"
            preview_mode = "OFF"
            preview_raw_enabled = False
            if isinstance(safe_spec, dict):
                task_name = _label(safe_spec.get("taskName"), task_id)
                raw_runtime = safe_spec.get("runtime")
                raw_preview = raw_runtime.get("preview") if isinstance(raw_runtime, dict) else None
                if isinstance(raw_preview, dict):
                    mode_candidate = str(raw_preview.get("annotatedMode") or "OFF")
                    if mode_candidate in {"OFF", "ON_DEMAND", "ALWAYS"}:
                        preview_mode = mode_candidate
                    preview_raw_enabled = bool(raw_preview.get("rawEnabled", False))
                scenarios = safe_spec.get("scenarios")
                if isinstance(scenarios, list) and scenarios:
                    labels = [
                        _label(s.get("scenarioName"), s.get("scenarioCode"), s.get("scenario"))
                        for s in scenarios
                        if isinstance(s, dict)
                    ]
                    joined = "、".join(label for label in labels if label)
                    if joined:
                        scenario = joined
                if scenario == "—":
                    scenario = str(
                        safe_spec.get("scenario") or safe_spec.get("scenarioCode") or "—"
                    )
            run = run_map.get((assignment_id, version))
            items.append(
                {
                    "assignmentId": assignment_id,
                    "version": version,
                    "taskId": task_id,
                    "taskName": task_name,
                    "instance": instance,
                    "digest": digest_str,
                    "digestShort": digest_str[:12],
                    "scenario": scenario,
                    "desiredState": "已接收（期望运行）",
                    "actualState": run.actual_state if run else RunState.PENDING_START.value,
                    "phase": run.phase if run else RunPhase.PENDING_START.value,
                    "runId": run.run_id if run else None,
                    "workerPid": run.worker_pid if run else None,
                    "previewMode": preview_mode,
                    "previewRawEnabled": preview_raw_enabled,
                    "leaseUntil": _format_iso_tz(run.lease_until, log_timezone) if run else None,
                    "reasonCode": run.reason_code if run else None,
                    "message": run.message if run else None,
                    "specJson": json.dumps(safe_spec, ensure_ascii=False, indent=2),
                }
            )
        return items
