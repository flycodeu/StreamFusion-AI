import re
import sqlite3
import subprocess
import sys
from contextlib import closing
from pathlib import Path

import pytest
from django.db import connection
from django.db.migrations.recorder import MigrationRecorder

from app.tasks.inbox.repository import TaskInbox

SQL = Path(__file__).resolve().parents[2] / "sql"


@pytest.mark.django_db
def test_mysql_snapshot_tracks_installed_tables_and_migrations():
    subprocess.run([sys.executable, SQL / "build_mysql.py", "--check"], check=True)
    script = (SQL / "streamfusion-node-mysql.sql").read_text(encoding="utf-8")
    tables = re.findall(r"^CREATE TABLE `([^`]+)`", script, re.MULTILINE)
    assert sorted(tables) == sorted(connection.introspection.table_names())
    migrated = re.findall(r"\('([^']+)', '([^']+)', UTC_TIMESTAMP\(6\)\)", script)
    assert set(migrated) == set(MigrationRecorder(connection).applied_migrations())


def test_sqlite_snapshot_matches_runtime_schema(tmp_path):
    inbox = TaskInbox(tmp_path / "inbox.sqlite3")
    inbox.initialize("test")
    sql = (SQL / "sqlite/任务收件箱.sql").read_text(encoding="utf-8")
    with (
        closing(sqlite3.connect(inbox.path)) as actual,
        closing(sqlite3.connect(":memory:")) as copy,
    ):
        copy.executescript(sql)
        for statement in ("PRAGMA table_info(task_config)", "PRAGMA index_list(task_config)"):
            assert actual.execute(statement).fetchall() == copy.execute(statement).fetchall()
