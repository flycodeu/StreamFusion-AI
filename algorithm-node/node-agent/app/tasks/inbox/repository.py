import sqlite3
from collections.abc import Iterator
from contextlib import closing, contextmanager
from pathlib import Path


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
