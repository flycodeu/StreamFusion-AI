"""Bounded claim reads and locks on the repository's current connection."""

from __future__ import annotations

from collections.abc import Sequence

from pymysql.connections import Connection
from pymysql.cursors import DictCursor

from camera_inspector.errors import InspectionError
from camera_inspector.persistence.db import Row, read_row, read_rows


def receipt(
    connection: Connection[DictCursor],
    node_id: str,
    boot_id: str,
    request_id: str,
    *,
    lock: bool = False,
) -> Row | None:
    return read_row(
        connection,
        "SELECT * FROM inspection_claim_receipt "
        "WHERE node_id=%s AND boot_id=%s AND request_id=%s" + (" FOR SHARE" if lock else ""),
        (node_id, boot_id, request_id),
    )


def lock_budgets(connection: Connection[DictCursor], keys: Sequence[str]) -> dict[str, Row]:
    ordered = sorted(set(keys))
    if not ordered:
        raise InspectionError("MISSING_BUDGET", 422)
    placeholders = ",".join(["%s"] * len(ordered))
    rows = read_rows(
        connection,
        f"SELECT * FROM inspection_budget WHERE budget_key IN ({placeholders}) "
        "ORDER BY budget_key FOR UPDATE",
        ordered,
    )
    if len(rows) != len(ordered):
        raise InspectionError("MISSING_BUDGET", 422)
    return {row["budget_key"]: row for row in rows}


def candidates(connection: Connection[DictCursor], control: Row, limit: int) -> list[Row]:
    after = ""
    args: list[object] = [control["plan_id"]]
    if control["claim_after_job_id"] is not None:
        after = " AND (deadline_at,due_at,job_id) > (%s,%s,%s)"
        args.extend(
            (
                control["claim_after_deadline"],
                control["claim_after_due"],
                control["claim_after_job_id"],
            )
        )
    args.append(limit)
    return read_rows(
        connection,
        "SELECT * FROM inspection_job WHERE plan_id=%s AND state='QUEUED' "
        "AND due_at<=UTC_TIMESTAMP(6) AND latest_start_at>UTC_TIMESTAMP(6)"
        + after
        + " ORDER BY deadline_at,due_at,job_id LIMIT %s",
        args,
    )
