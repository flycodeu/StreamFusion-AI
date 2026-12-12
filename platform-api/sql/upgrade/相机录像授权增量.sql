-- 已有库备份后执行。历史点位默认禁止告警录像，重复执行保留已有授权。
SET @recording_sql = IF(
    EXISTS (SELECT 1 FROM information_schema.columns
        WHERE table_schema=DATABASE() AND table_name='camera_channel' AND column_name='recording_allowed'),
    'SELECT 1',
    'ALTER TABLE camera_channel ADD COLUMN recording_allowed TINYINT(1) NOT NULL DEFAULT 0 COMMENT ''允许算法告警录像，默认关闭'' AFTER remark');
PREPARE recording_change FROM @recording_sql;
EXECUTE recording_change;
DEALLOCATE PREPARE recording_change;
