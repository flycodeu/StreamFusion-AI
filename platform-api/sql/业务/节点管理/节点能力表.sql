CREATE TABLE IF NOT EXISTS algo_node_capability (
    node_id VARCHAR(64) CHARACTER SET ascii NOT NULL PRIMARY KEY COMMENT '节点标识',
    instance_id CHAR(36) CHARACTER SET ascii NOT NULL COMMENT '节点实例ID',
    sample_sequence BIGINT NOT NULL COMMENT '实例能力采样序号',
    report_json TEXT NULL COMMENT '节点能力摘要JSON',
    received_at DATETIME(6) NULL COMMENT '平台接收时间',
    last_attempt_ok BOOLEAN NOT NULL DEFAULT TRUE COMMENT '最近一次能力上报是否通过校验',
    CONSTRAINT fk_algo_cap_node FOREIGN KEY (node_id) REFERENCES algo_node(node_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='节点当前实例最近一次能力报告';
