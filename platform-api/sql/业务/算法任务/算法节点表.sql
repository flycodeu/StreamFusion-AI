CREATE TABLE algo_node (
    node_id VARCHAR(64) CHARACTER SET ascii NOT NULL PRIMARY KEY,
    instance_id CHAR(36) CHARACTER SET ascii NOT NULL,
    name VARCHAR(96) NOT NULL,
    scenario_codes TEXT NOT NULL,
    last_heartbeat_at DATETIME(6) NOT NULL,
    assignment_revision BIGINT NOT NULL DEFAULT 0
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='已认证算法节点与分配清单修订';
