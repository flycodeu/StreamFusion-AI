-- 已有库备份后执行一次，再启动新版平台。已有分配收到首条上报前，视频源状态未知。
ALTER TABLE algo_task_assignment
    ADD COLUMN source_health_sequence BIGINT NOT NULL DEFAULT 0 COMMENT '本次运行最后接收的视频源状态序号',
    ADD COLUMN source_health_json TEXT NULL COMMENT '视频源状态及最近一次断流恢复时间';
