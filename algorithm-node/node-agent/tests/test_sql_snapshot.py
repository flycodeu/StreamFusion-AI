import re
import subprocess
import sys
from pathlib import Path

import pytest
from django.db import connection
from django.db.migrations.recorder import MigrationRecorder

SQL = Path(__file__).resolve().parents[2] / "sql"


@pytest.mark.django_db
def test_mysql_snapshot_tracks_installed_tables_and_migrations():
    subprocess.run([sys.executable, SQL / "build_mysql.py", "--check"], check=True)
    script = (SQL / "streamfusion-node-mysql.sql").read_text(encoding="utf-8")
    tables = re.findall(r"^CREATE TABLE `([^`]+)`", script, re.MULTILINE)
    assert {
        "platform_source",
        "task_config",
        "task_run",
        "task_history",
        "node_event_record",
        "node_event_image",
    } <= set(tables)
    assert sorted(tables) == sorted(connection.introspection.table_names())
    migrated = re.findall(r"\('([^']+)', '([^']+)', UTC_TIMESTAMP\(6\)\)", script)
    assert ("tasks", "0001_initial") in migrated
    assert ("event_records", "0001_initial") in migrated
    assert set(migrated) == set(MigrationRecorder(connection).applied_migrations())
