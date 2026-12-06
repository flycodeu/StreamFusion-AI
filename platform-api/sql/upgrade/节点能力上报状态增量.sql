-- 允许记录首次上报被拒，同时保留最近一次通过校验的样本。已有样本默认已通过。
SET @ddl = IF(EXISTS(SELECT 1 FROM information_schema.columns
    WHERE table_schema=DATABASE() AND table_name='algo_node_capability' AND column_name='last_attempt_ok'),
    'SELECT 1',
    'ALTER TABLE algo_node_capability MODIFY report_json TEXT NULL COMMENT ''节点能力摘要JSON'', MODIFY received_at DATETIME(6) NULL COMMENT ''平台接收时间'', ADD last_attempt_ok BOOLEAN NOT NULL DEFAULT TRUE COMMENT ''最近一次能力上报是否通过校验'''
);
PREPARE stmt FROM @ddl;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;
