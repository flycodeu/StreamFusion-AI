-- 停止平台和算法节点写入，完成备份后执行一次。
SET NAMES utf8mb4;
SET time_zone='+08:00';

ALTER TABLE algo_task_version ADD COLUMN stream_profile_id BIGINT AFTER camera_id;
UPDATE algo_task_version
SET stream_profile_id = CAST(JSON_UNQUOTE(JSON_EXTRACT(config_json, '$.camera.streamProfileId')) AS UNSIGNED)
WHERE JSON_VALID(config_json)
  AND JSON_TYPE(JSON_EXTRACT(config_json, '$.camera.streamProfileId')) IN ('STRING', 'INTEGER')
  AND JSON_UNQUOTE(JSON_EXTRACT(config_json, '$.camera.streamProfileId')) REGEXP '^[1-9][0-9]{0,18}$';

ALTER TABLE algo_task DROP FOREIGN KEY fk_algo_task_channel;
ALTER TABLE algo_task_assignment ADD COLUMN source_fingerprint VARCHAR(128) CHARACTER SET ascii AFTER spec_sha256;
ALTER TABLE algo_task_result ADD COLUMN result_kind VARCHAR(16) NOT NULL DEFAULT 'ALARM',
    ADD COLUMN output_json TEXT NULL;

START TRANSACTION;
UPDATE algo_task_assignment
SET state='REVOKING', stopped_at=COALESCE(stopped_at, CURRENT_TIMESTAMP(6))
WHERE state IN ('PENDING_SYNC', 'ACCEPTED', 'RUNNING', 'REJECTED');
UPDATE algo_task
SET active_assignment_id=NULL, applied_version=NULL, actual_state='WAITING_NODE',
    reason='SOURCE_CONFIGURATION_CHANGED'
WHERE desired_state='RUNNING';
COMMIT;
