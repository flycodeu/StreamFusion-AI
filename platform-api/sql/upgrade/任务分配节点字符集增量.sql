-- 增量升级：统一 algo_task_assignment.node_id 字符集为 ascii，与 algo_node / algo_node_profile / algo_node_capability 保持一致
-- 幂等执行，可直接应用于既有 MySQL 8 库（无需重建表）
ALTER TABLE algo_task_assignment
    MODIFY COLUMN node_id VARCHAR(64) CHARACTER SET ascii NOT NULL;
