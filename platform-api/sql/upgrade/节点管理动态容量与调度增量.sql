-- 增量升级：为 algo_node_profile 补充并发参考软上限、调度状态与含鉴权码流开关（MySQL 8.0 幂等写法）

SET @add_max_tasks = IF(
    EXISTS(SELECT 1 FROM information_schema.COLUMNS WHERE TABLE_SCHEMA=DATABASE() AND TABLE_NAME='algo_node_profile' AND COLUMN_NAME='max_tasks'),
    'SELECT 1',
    'ALTER TABLE algo_node_profile ADD COLUMN max_tasks INT NULL COMMENT ''并发任务参考软上限（可选）'' AFTER last_probe_message'
);
PREPARE stmt FROM @add_max_tasks; EXECUTE stmt; DEALLOCATE PREPARE stmt;

SET @add_schedulable = IF(
    EXISTS(SELECT 1 FROM information_schema.COLUMNS WHERE TABLE_SCHEMA=DATABASE() AND TABLE_NAME='algo_node_profile' AND COLUMN_NAME='schedulable'),
    'SELECT 1',
    'ALTER TABLE algo_node_profile ADD COLUMN schedulable VARCHAR(16) CHARACTER SET ascii NOT NULL DEFAULT ''ACTIVE'' COMMENT ''调度状态：ACTIVE、DRAINING、DISABLED'' AFTER max_tasks'
);
PREPARE stmt FROM @add_schedulable; EXECUTE stmt; DEALLOCATE PREPARE stmt;

SET @add_cred_stream = IF(
    EXISTS(SELECT 1 FROM information_schema.COLUMNS WHERE TABLE_SCHEMA=DATABASE() AND TABLE_NAME='algo_node_profile' AND COLUMN_NAME='allow_credentialed_stream'),
    'SELECT 1',
    'ALTER TABLE algo_node_profile ADD COLUMN allow_credentialed_stream BOOLEAN NOT NULL DEFAULT TRUE COMMENT ''是否允许下发含鉴权信息的RTSP码流'' AFTER schedulable'
);
PREPARE stmt FROM @add_cred_stream; EXECUTE stmt; DEALLOCATE PREPARE stmt;

SET @add_ck_max_tasks = IF(
    EXISTS(SELECT 1 FROM information_schema.TABLE_CONSTRAINTS WHERE CONSTRAINT_SCHEMA=DATABASE() AND TABLE_NAME='algo_node_profile' AND CONSTRAINT_NAME='ck_algo_node_max_tasks'),
    'SELECT 1',
    'ALTER TABLE algo_node_profile ADD CONSTRAINT ck_algo_node_max_tasks CHECK (max_tasks IS NULL OR (max_tasks >= 1 AND max_tasks <= 10000))'
);
PREPARE stmt FROM @add_ck_max_tasks; EXECUTE stmt; DEALLOCATE PREPARE stmt;

SET @add_ck_schedulable = IF(
    EXISTS(SELECT 1 FROM information_schema.TABLE_CONSTRAINTS WHERE CONSTRAINT_SCHEMA=DATABASE() AND TABLE_NAME='algo_node_profile' AND CONSTRAINT_NAME='ck_algo_node_schedulable'),
    'SELECT 1',
    'ALTER TABLE algo_node_profile ADD CONSTRAINT ck_algo_node_schedulable CHECK (schedulable IN (''ACTIVE'', ''DRAINING'', ''DISABLED''))'
);
PREPARE stmt FROM @add_ck_schedulable; EXECUTE stmt; DEALLOCATE PREPARE stmt;
