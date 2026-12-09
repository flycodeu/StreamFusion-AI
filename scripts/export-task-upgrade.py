"""Print the additive P0 task upgrade for a database with the P0-01 catalog installed."""
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1] / "platform-api/sql"
SOURCES = ("算法任务表", "算法任务场景引用表", "算法任务版本表", "算法任务分配表", "算法任务操作表", "算法节点表", "算法任务结果表", "算法结果修订回执表")


def menu_upgrade_parts() -> tuple[str, str]:
    menu_sql = (ROOT / "upgrade/算法管理菜单增量.sql").read_text(encoding="utf-8")
    menu_checks, marker, menu_writes = menu_sql.partition("-- BEGIN ALGORITHM MENU WRITES")
    if not marker:
        raise ValueError("Missing menu upgrade boundary")
    return menu_checks, menu_writes


def generate() -> str:
    # The guard rejects collisions before the first DDL statement. Use the default mysql batch
    # behavior (stop on error). Existing catalog and ordinary role bindings are never recreated.
    guard = """
SET NAMES utf8mb4;
CREATE TEMPORARY TABLE p0_upgrade_guard(ok TINYINT NOT NULL CHECK(ok=1));
INSERT INTO p0_upgrade_guard SELECT
    (SELECT COUNT(*) FROM information_schema.tables WHERE table_schema=DATABASE()
        AND table_name IN ('algo_scenario','algo_scenario_category')) = 2
    AND NOT EXISTS(SELECT 1 FROM information_schema.tables WHERE table_schema=DATABASE()
        AND table_name IN ('algo_task','algo_task_scenario_ref','algo_task_version','algo_task_assignment','algo_task_operation','algo_task_result','algo_task_result_receipt','algo_node'));
"""
    menu_checks, menu_writes = menu_upgrade_parts()
    tables = [(ROOT / "业务/算法任务" / (name + ".sql")).read_text(encoding="utf-8") for name in SOURCES]
    return "\n".join([guard.strip(), menu_checks, *tables, menu_writes, "DROP TEMPORARY TABLE p0_upgrade_guard;"]) + "\n"


def upgrade_task_preview() -> str:
    """Preserve experimental snapshots and events separately from authenticated node results."""
    guard = """
SET NAMES utf8mb4;
CREATE TEMPORARY TABLE p0_node_upgrade_guard(ok TINYINT NOT NULL CHECK(ok=1));
INSERT INTO p0_node_upgrade_guard SELECT
    EXISTS(SELECT 1 FROM sys_menu WHERE id=1202 AND module_key='algorithm_task')
    AND EXISTS(SELECT 1 FROM information_schema.tables WHERE table_schema=DATABASE() AND table_name='algo_mock_result')
    AND NOT EXISTS(SELECT 1 FROM information_schema.tables WHERE table_schema=DATABASE() AND table_name IN ('algo_node','algo_task_result','algo_task_result_receipt'))
    AND NOT EXISTS(SELECT 1 FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='algo_task_assignment' AND column_name='instance_id');
ALTER TABLE algo_task_version ADD COLUMN target_node_id VARCHAR(64) CHARACTER SET ascii;
ALTER TABLE algo_task_assignment ADD COLUMN instance_id CHAR(36) CHARACTER SET ascii,
    ADD COLUMN node_name_snapshot VARCHAR(96),
    ADD COLUMN reason_code VARCHAR(64) CHARACTER SET ascii,
    ADD KEY idx_algo_node_work(node_id,instance_id,state);
"""
    retire = """
START TRANSACTION;
UPDATE algo_task_assignment SET state='ARCHIVED' WHERE instance_id IS NULL;
UPDATE algo_task SET active_assignment_id=NULL,applied_version=NULL,observed_at=NULL,
    actual_state=CASE WHEN desired_state='RUNNING' THEN 'WAITING_NODE' ELSE 'STOPPED' END,
    reason=CASE WHEN desired_state='RUNNING' THEN 'REPUBLISH_REQUIRED' ELSE NULL END,
    version=version+1 WHERE published_version>0;
COMMIT;
DROP TEMPORARY TABLE p0_node_upgrade_guard;
"""
    # Legacy allocations may lack an authenticated instance. Keep NULL for those archived rows.
    # Empty preview databases can use the same NOT NULL constraint as a fresh installation.
    column_rule = """
SET @instance_constraint = IF(EXISTS (SELECT 1 FROM algo_task_assignment WHERE instance_id IS NULL),
    'SELECT 1', 'ALTER TABLE algo_task_assignment MODIFY instance_id CHAR(36) CHARACTER SET ascii NOT NULL');
PREPARE apply_instance_constraint FROM @instance_constraint;
EXECUTE apply_instance_constraint;
DEALLOCATE PREPARE apply_instance_constraint;
"""
    menu_checks, menu_writes = menu_upgrade_parts()
    directory = ROOT / "业务/算法任务"
    return "\n".join([menu_checks, guard.strip(), column_rule.strip(),
                      (directory / "算法节点表.sql").read_text(encoding="utf-8"),
                      (directory / "算法任务结果表.sql").read_text(encoding="utf-8"),
                      (directory / "算法结果修订回执表.sql").read_text(encoding="utf-8"),
                      retire.strip(), menu_writes]) + "\n"



if __name__ == "__main__":
    import argparse
    import sys

    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--from-task-preview", action="store_true",
                        help="upgrade an existing 61-table task preview and retain its historical rows")
    args = parser.parse_args()
    sql = upgrade_task_preview() if args.from_task_preview else generate()
    sys.stdout.buffer.write(sql.encode("utf-8"))
