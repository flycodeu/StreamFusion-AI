-- 停止平台写入、完成备份后，在已有节点任务库执行。mysql 批处理遇错即停。
SET NAMES utf8mb4;
SET time_zone='+08:00';
SELECT device_id,GROUP_CONCAT(group_id ORDER BY group_id) AS conflicting_group_ids
FROM camera_device_group GROUP BY device_id HAVING COUNT(*)>1;
CREATE TEMPORARY TABLE sf_single_group_guard(ok INT NOT NULL CHECK(ok=1));
INSERT INTO sf_single_group_guard SELECT NOT EXISTS (
    SELECT 1 FROM camera_device_group GROUP BY device_id HAVING COUNT(*)>1);
SET @ddl=IF(NOT EXISTS(SELECT 1 FROM information_schema.statistics WHERE table_schema=DATABASE() AND table_name='camera_device_group' AND index_name='uq_camera_device_single_group'),'ALTER TABLE camera_device_group ADD CONSTRAINT uq_camera_device_single_group UNIQUE(device_id)','SELECT 1');
PREPARE apply_ddl FROM @ddl;
EXECUTE apply_ddl;
DEALLOCATE PREPARE apply_ddl;
SET @ddl=IF(NOT EXISTS(SELECT 1 FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='algo_scenario' AND column_name='catalog_slot'),'ALTER TABLE algo_scenario ADD COLUMN catalog_slot BIGINT NOT NULL DEFAULT 0','SELECT 1');
PREPARE apply_ddl FROM @ddl;
EXECUTE apply_ddl;
DEALLOCATE PREPARE apply_ddl;
SET @ddl=IF(NOT EXISTS(SELECT 1 FROM information_schema.statistics WHERE table_schema=DATABASE() AND table_name='algo_scenario' AND index_name='uq_algo_scenario_code' AND column_name='catalog_slot'),'ALTER TABLE algo_scenario DROP INDEX uq_algo_scenario_code, ADD CONSTRAINT uq_algo_scenario_code UNIQUE(scenario_code,catalog_slot)','SELECT 1');
PREPARE apply_ddl FROM @ddl;
EXECUTE apply_ddl;
DEALLOCATE PREPARE apply_ddl;
SET @ddl=IF(NOT EXISTS(SELECT 1 FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='algo_task_assignment' AND column_name='accepted_at'),'ALTER TABLE algo_task_assignment ADD COLUMN accepted_at DATETIME(6)','SELECT 1');
PREPARE apply_ddl FROM @ddl;
EXECUTE apply_ddl;
DEALLOCATE PREPARE apply_ddl;
UPDATE algo_task_assignment SET accepted_at=DATE_SUB(lease_until,INTERVAL 45 SECOND) WHERE state='ACCEPTED' AND accepted_at IS NULL AND lease_until IS NOT NULL;
SET @ddl=IF(NOT EXISTS(SELECT 1 FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='algo_task_result' AND column_name='group_id'),'ALTER TABLE algo_task_result ADD COLUMN group_id BIGINT','SELECT 1');
PREPARE apply_ddl FROM @ddl;
EXECUTE apply_ddl;
DEALLOCATE PREPARE apply_ddl;
SET @ddl=IF(NOT EXISTS(SELECT 1 FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='algo_task_result' AND column_name='root_group_id'),'ALTER TABLE algo_task_result ADD COLUMN root_group_id BIGINT','SELECT 1');
PREPARE apply_ddl FROM @ddl;
EXECUTE apply_ddl;
DEALLOCATE PREPARE apply_ddl;
SET @ddl=IF(NOT EXISTS(SELECT 1 FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='algo_task_result' AND column_name='group_path_json'),'ALTER TABLE algo_task_result ADD COLUMN group_path_json VARCHAR(512)','SELECT 1');
PREPARE apply_ddl FROM @ddl;
EXECUTE apply_ddl;
DEALLOCATE PREPARE apply_ddl;
CREATE TABLE IF NOT EXISTS camera_group_history (
    id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
    subject_kind VARCHAR(8) CHARACTER SET ascii NOT NULL,
    subject_id BIGINT NOT NULL,
    target_id BIGINT,
    effective_at DATETIME(6) NOT NULL,
    CONSTRAINT ck_camera_history_kind CHECK(subject_kind IN ('DEVICE','GROUP')),
    INDEX ix_camera_history_time(subject_kind,subject_id,effective_at,id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='设备直属分组及分组父级的生效历史';
START TRANSACTION;
SET @baseline_at=CURRENT_TIMESTAMP(6);
INSERT INTO camera_group_history(subject_kind,subject_id,target_id,effective_at)
SELECT 'GROUP',g.id,g.parent_id,@baseline_at FROM camera_group g
WHERE NOT EXISTS(SELECT 1 FROM camera_group_history h WHERE h.subject_kind='GROUP' AND h.subject_id=g.id);
INSERT INTO camera_group_history(subject_kind,subject_id,target_id,effective_at)
SELECT 'DEVICE',m.device_id,m.group_id,@baseline_at FROM camera_device_group m
WHERE NOT EXISTS(SELECT 1 FROM camera_group_history h WHERE h.subject_kind='DEVICE' AND h.subject_id=m.device_id);
COMMIT;
DROP TEMPORARY TABLE sf_single_group_guard;
