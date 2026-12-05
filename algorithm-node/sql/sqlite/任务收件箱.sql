-- task_config · 已接收的平台任务快照，按分配 ID 和任务版本去重。
CREATE TABLE IF NOT EXISTS task_config (
    assignment_id TEXT NOT NULL,
    version INTEGER NOT NULL,
    task_id TEXT NOT NULL,
    instance TEXT NOT NULL,
    digest TEXT NOT NULL,
    spec BLOB NOT NULL,
    PRIMARY KEY (assignment_id, version)
);
