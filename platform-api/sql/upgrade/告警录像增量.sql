-- 适用于已完成识别结果增量的现有库。备份后使用 mysql 默认遇错停止行为。
-- 历史事件保持 NULL，回退应用时保留该列及已接收的回执。
SET @video_sql = IF(
    EXISTS (SELECT 1 FROM information_schema.columns
        WHERE table_schema=DATABASE() AND table_name='algo_task_result' AND column_name='video_json'),
    'SELECT 1',
    'ALTER TABLE algo_task_result ADD COLUMN video_json TEXT NULL COMMENT ''告警录像回执与已核验的存储定位''');
PREPARE video_change FROM @video_sql;
EXECUTE video_change;
DEALLOCATE PREPARE video_change;

-- 旧分配在升级前没有录像授权，历史数据无需回填。
SET @video_sql = IF(
    EXISTS (SELECT 1 FROM information_schema.columns
        WHERE table_schema=DATABASE() AND table_name='algo_task_assignment' AND column_name='video_revoked_at'),
    'SELECT 1',
    'ALTER TABLE algo_task_assignment ADD COLUMN video_revoked_at DATETIME(6) NULL COMMENT ''本次分配首次撤销录像授权的时间''');
PREPARE video_change FROM @video_sql;
EXECUTE video_change;
DEALLOCATE PREPARE video_change;
