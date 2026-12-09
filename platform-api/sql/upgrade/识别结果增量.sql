-- 在已有算法任务库执行。先备份，使用 mysql 默认遇错停止行为。DDL 可重入。
SET @result_old_concat = @@session.group_concat_max_len;
SET SESSION group_concat_max_len = 16384;
CREATE TEMPORARY TABLE result_menu_guard(ok TINYINT NOT NULL CHECK(ok=1));
INSERT INTO result_menu_guard SELECT EXISTS(SELECT 1 FROM sys_menu WHERE id=1200 AND type='DIRECTORY')
 AND NOT EXISTS(SELECT 1 FROM sys_menu WHERE
 (id=1203 AND (NOT(parent_id <=> 1200) OR type<>'PAGE' OR NOT(route_name <=> 'AlgorithmResults') OR NOT(path <=> '/algorithm/recognition-results') OR NOT(module_key <=> 'algorithm_result') OR NOT(component_key <=> '/algorithm/Results')))
 OR (id<>1203 AND (route_name='AlgorithmResults' OR path='/algorithm/recognition-results' OR module_key='algorithm_result' OR component_key='/algorithm/Results')));

SELECT GROUP_CONCAT(needed.ddl ORDER BY needed.cname SEPARATOR ', ') INTO @result_additions
FROM (
    SELECT 'node_name_snapshot' AS cname, 'ADD COLUMN node_name_snapshot VARCHAR(96)' AS ddl
) needed LEFT JOIN information_schema.columns installed
    ON installed.table_schema = DATABASE() AND installed.table_name = 'algo_task_assignment' AND installed.column_name = needed.cname
WHERE installed.column_name IS NULL;
SET @result_sql = IF(@result_additions IS NULL, 'SELECT 1', CONCAT('ALTER TABLE algo_task_assignment ', @result_additions));
PREPARE result_change FROM @result_sql;
EXECUTE result_change;
DEALLOCATE PREPARE result_change;

SELECT GROUP_CONCAT(needed.ddl ORDER BY needed.cname SEPARATOR ', ') INTO @result_additions
FROM (
    SELECT 'task_id' AS cname, 'ADD COLUMN task_id BIGINT NULL' AS ddl
    UNION ALL
    SELECT 'camera_id', 'ADD COLUMN camera_id BIGINT NULL'
    UNION ALL
    SELECT 'run_id', 'ADD COLUMN run_id VARCHAR(64) NULL'
    UNION ALL
    SELECT 'assignment_epoch', 'ADD COLUMN assignment_epoch BIGINT NULL'
    UNION ALL
    SELECT 'source_node_id', 'ADD COLUMN source_node_id VARCHAR(64) CHARACTER SET ascii NULL'
    UNION ALL
    SELECT 'source_node_name', 'ADD COLUMN source_node_name VARCHAR(96) NULL'
    UNION ALL
    SELECT 'source_instance_id', 'ADD COLUMN source_instance_id CHAR(36) CHARACTER SET ascii NULL'
    UNION ALL
    SELECT 'reason_code', 'ADD COLUMN reason_code VARCHAR(64) NULL'
    UNION ALL
    SELECT 'subject_key', 'ADD COLUMN subject_key VARCHAR(128) NULL'
    UNION ALL
    SELECT 'confidence', 'ADD COLUMN confidence DECIMAL(7,6) NULL'
    UNION ALL
    SELECT 'model_code', 'ADD COLUMN model_code VARCHAR(128) NULL'
    UNION ALL
    SELECT 'model_sha256', 'ADD COLUMN model_sha256 CHAR(64) CHARACTER SET ascii NULL'
    UNION ALL
    SELECT 'source_width', 'ADD COLUMN source_width INT NULL'
    UNION ALL
    SELECT 'source_height', 'ADD COLUMN source_height INT NULL'
    UNION ALL
    SELECT 'total_box_count', 'ADD COLUMN total_box_count INT NULL'
    UNION ALL
    SELECT 'boxes_json', 'ADD COLUMN boxes_json JSON NULL'
    UNION ALL
    SELECT 'received_at', 'ADD COLUMN received_at DATETIME(6) NULL'
    UNION ALL
    SELECT 'time_source', 'ADD COLUMN time_source VARCHAR(24) NULL'
    UNION ALL
    SELECT 'last_revision', 'ADD COLUMN last_revision INT NULL'
    UNION ALL
    SELECT 'annotated_state', 'ADD COLUMN annotated_state VARCHAR(24) CHARACTER SET ascii NULL'
    UNION ALL
    SELECT 'image_error_code', 'ADD COLUMN image_error_code VARCHAR(64) NULL'
    UNION ALL
    SELECT 'storage_instance_id', 'ADD COLUMN storage_instance_id BIGINT NULL'
    UNION ALL
    SELECT 'bucket', 'ADD COLUMN bucket VARCHAR(63) NULL'
    UNION ALL
    SELECT 'object_key', 'ADD COLUMN object_key VARCHAR(1024) NULL'
    UNION ALL
    SELECT 'image_size_bytes', 'ADD COLUMN image_size_bytes BIGINT NULL'
    UNION ALL
    SELECT 'image_sha256', 'ADD COLUMN image_sha256 CHAR(64) CHARACTER SET ascii NULL'
) needed LEFT JOIN information_schema.columns installed
    ON installed.table_schema = DATABASE() AND installed.table_name = 'algo_task_result' AND installed.column_name = needed.cname
WHERE installed.column_name IS NULL;
SET @result_sql = IF(@result_additions IS NULL, 'SELECT 1', CONCAT('ALTER TABLE algo_task_result ', @result_additions));
PREPARE result_change FROM @result_sql;
EXECUTE result_change;
DEALLOCATE PREPARE result_change;

SELECT GROUP_CONCAT(needed.ddl ORDER BY needed.cname SEPARATOR ', ') INTO @result_additions
FROM (
    SELECT 'ix_result_observed' AS cname, 'ADD INDEX ix_result_observed (observed_at DESC,event_id ASC)' AS ddl
    UNION ALL
    SELECT 'ix_result_camera_observed','ADD INDEX ix_result_camera_observed (camera_id,observed_at DESC,event_id ASC)'
) needed LEFT JOIN information_schema.statistics installed
    ON installed.table_schema = DATABASE() AND installed.table_name = 'algo_task_result' AND installed.index_name = needed.cname
WHERE installed.index_name IS NULL;
SET @result_sql = IF(@result_additions IS NULL, 'SELECT 1', CONCAT('ALTER TABLE algo_task_result ', @result_additions));
PREPARE result_change FROM @result_sql;
EXECUTE result_change;
DEALLOCATE PREPARE result_change;

SELECT GROUP_CONCAT(needed.ddl ORDER BY needed.cname SEPARATOR ', ') INTO @result_additions
FROM (
    SELECT 'ck_algo_result_confidence' AS cname, 'ADD CONSTRAINT ck_algo_result_confidence CHECK (confidence BETWEEN 0 AND 1)' AS ddl
) needed LEFT JOIN information_schema.table_constraints installed
    ON installed.constraint_schema = DATABASE() AND installed.table_name = 'algo_task_result' AND installed.constraint_name = needed.cname
WHERE installed.constraint_name IS NULL;
SET @result_sql = IF(@result_additions IS NULL, 'SELECT 1', CONCAT('ALTER TABLE algo_task_result ', @result_additions));
PREPARE result_change FROM @result_sql;
EXECUTE result_change;
DEALLOCATE PREPARE result_change;

CREATE TABLE IF NOT EXISTS algo_task_result_receipt (
    event_id CHAR(36) CHARACTER SET ascii NOT NULL,
    revision INT NOT NULL,
    operation VARCHAR(24) CHARACTER SET ascii NOT NULL,
    payload_sha256 CHAR(64) CHARACTER SET ascii NOT NULL,
    accepted_at DATETIME(6) NOT NULL,
    PRIMARY KEY (event_id, revision),
    CONSTRAINT fk_algo_result_receipt_event
        FOREIGN KEY (event_id) REFERENCES algo_task_result(event_id),
    CONSTRAINT ck_algo_result_receipt_revision CHECK (revision >= 1)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

-- 分批回填只处理可由原分配与冻结版本确定的字段，不伪造历史接收时间及分数。
DROP TEMPORARY TABLE IF EXISTS result_backfill_keys;
CREATE TEMPORARY TABLE result_backfill_keys (event_id CHAR(36) CHARACTER SET ascii PRIMARY KEY);
DROP PROCEDURE IF EXISTS sf_backfill_recognition_results;
DELIMITER //
CREATE PROCEDURE sf_backfill_recognition_results()
BEGIN
  DECLARE last_key CHAR(36) DEFAULT '';
  REPEAT
    DELETE FROM result_backfill_keys;
    INSERT INTO result_backfill_keys SELECT event_id FROM algo_task_result
      WHERE event_id > last_key AND camera_id IS NULL ORDER BY event_id LIMIT 2000;
    SELECT MAX(event_id) INTO last_key FROM result_backfill_keys;
    UPDATE algo_task_result e JOIN result_backfill_keys k ON k.event_id=e.event_id
      JOIN algo_task_assignment a ON a.id=e.assignment_id AND a.task_version=e.task_version
      JOIN algo_task_version v ON v.task_id=a.task_id AND v.task_version=a.task_version
      SET e.task_id=v.task_id,e.camera_id=v.camera_id,e.run_id=a.run_id,e.assignment_epoch=a.epoch,
          e.source_node_id=a.node_id,e.source_instance_id=a.instance_id,e.annotated_state='LEGACY_UNKNOWN'
      WHERE e.camera_id IS NULL;
  UNTIL last_key IS NULL END REPEAT;
END//
DELIMITER ;
CALL sf_backfill_recognition_results();
DROP PROCEDURE sf_backfill_recognition_results;
DROP TEMPORARY TABLE result_backfill_keys;
START TRANSACTION;
INSERT INTO sys_menu(id,parent_id,name,type,route_name,path,component_key,module_key,icon,sort_order,visible,enabled)
SELECT 1203, 1200, '识别结果', 'PAGE', 'AlgorithmResults', '/algorithm/recognition-results', '/algorithm/Results', 'algorithm_result', 'picture', 3, TRUE, TRUE WHERE NOT EXISTS(SELECT 1 FROM sys_menu WHERE id=1203);
INSERT INTO sys_role_menu(role_id,menu_id) SELECT r.id,1203 FROM sys_role r WHERE r.code='SUPER_ADMIN'
 AND NOT EXISTS(SELECT 1 FROM sys_role_menu m WHERE m.role_id=r.id AND m.menu_id=1203);
COMMIT;
DROP TEMPORARY TABLE result_menu_guard;
SET SESSION group_concat_max_len = @result_old_concat;
