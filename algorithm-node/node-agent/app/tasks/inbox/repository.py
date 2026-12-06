import json
import sqlite3
from collections.abc import Iterator
from contextlib import closing, contextmanager
from pathlib import Path
from typing import Any

from app.diagnostics.logging import redact


def _redact_obj(value: Any) -> Any:
    if isinstance(value, str):
        return redact(value)
    if isinstance(value, dict):
        return {k: _redact_obj(v) for k, v in value.items()}
    if isinstance(value, list):
        return [_redact_obj(item) for item in value]
    return value


class TaskInbox:
    def __init__(self, path: Path) -> None:
        self.path = path

    @contextmanager
    def _connection(self) -> Iterator[sqlite3.Connection]:
        with closing(sqlite3.connect(self.path, timeout=2)) as db, db:
            db.execute("PRAGMA max_page_count=16384")
            yield db

    def initialize(self, instance: str) -> None:
        with self._connection() as db:
            db.execute("""CREATE TABLE IF NOT EXISTS task_config (
                assignment_id TEXT NOT NULL, version INTEGER NOT NULL, task_id TEXT NOT NULL,
                instance TEXT NOT NULL, digest TEXT NOT NULL, spec BLOB NOT NULL,
                PRIMARY KEY(assignment_id,version))""")
            # Successful registration fences all previous instances of this node.
            db.execute("DELETE FROM task_config WHERE instance<>?", (instance,))

    def digest(self, assignment_id: str, version: int) -> str | None:
        with self._connection() as db:
            row = db.execute(
                "SELECT digest FROM task_config WHERE assignment_id=? AND version=?",
                (assignment_id, version),
            ).fetchone()
        return str(row[0]) if row else None

    def store(
        self, assignment_id: str, version: int, task_id: str, instance: str, digest: str, raw: bytes
    ) -> None:
        with self._connection() as db:
            db.execute(
                "INSERT INTO task_config (assignment_id, version, task_id, instance, digest, spec) "
                "VALUES (?,?,?,?,?,?)",
                (assignment_id, version, task_id, instance, digest, raw),
            )

    def discard(self, assignment_id: str, version: int) -> None:
        with self._connection() as db:
            db.execute(
                "DELETE FROM task_config WHERE assignment_id=? AND version=?",
                (assignment_id, version),
            )

    def list_configs(self) -> list[dict[str, Any]]:
        if not self.path.is_file():
            return []
        try:
            with closing(sqlite3.connect(self.path, timeout=2)) as db:
                rows = db.execute(
                    "SELECT assignment_id, version, task_id, instance, digest, spec "
                    "FROM task_config ORDER BY assignment_id ASC, version DESC"
                ).fetchall()
        except sqlite3.OperationalError:
            return []

        items: list[dict[str, Any]] = []
        for assignment_id, version, task_id, instance, digest, raw_spec in rows:
            raw_text = (
                bytes(raw_spec).decode("utf-8", errors="replace")
                if isinstance(raw_spec, (bytes, bytearray, memoryview))
                else str(raw_spec)
            )
            try:
                parsed: Any = json.loads(raw_text)
            except ValueError:
                parsed = {"raw": raw_text}
            safe_spec = _redact_obj(parsed)
            scenario = "—"
            if isinstance(safe_spec, dict):
                scenarios = safe_spec.get("scenarios")
                if isinstance(scenarios, list) and scenarios:
                    codes = [
                        str(s.get("scenarioCode") or s.get("scenario") or "")
                        for s in scenarios
                        if isinstance(s, dict)
                    ]
                    joined = ", ".join(c for c in codes if c)
                    if joined:
                        scenario = joined
                if scenario == "—":
                    scenario = str(
                        safe_spec.get("scenario") or safe_spec.get("scenarioCode") or "—"
                    )
            digest_str = str(digest)
            items.append(
                {
                    "assignmentId": str(assignment_id),
                    "version": int(version),
                    "taskId": str(task_id),
                    "instance": str(instance),
                    "digest": digest_str,
                    "digestShort": digest_str[:12],
                    "scenario": scenario,
                    "desiredState": "已接收（期望运行）",
                    "actualState": "未接入执行器",
                    "specJson": json.dumps(safe_spec, ensure_ascii=False, indent=2),
                }
            )
        return items
