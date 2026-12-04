CREATE TABLE algo_task_result (
    event_id CHAR(36) CHARACTER SET ascii NOT NULL PRIMARY KEY,
    assignment_id BIGINT NOT NULL,
    task_version BIGINT NOT NULL,
    binding_id VARCHAR(64) CHARACTER SET ascii NOT NULL,
    task_name VARCHAR(160) NOT NULL,
    camera_name VARCHAR(160) NOT NULL,
    group_id BIGINT,
    root_group_id BIGINT,
    group_path_json VARCHAR(512),
    scenario_name VARCHAR(64) NOT NULL,
    scenario_code VARCHAR(64) NOT NULL,
    run_mode VARCHAR(16) NOT NULL,
    evidence_ref CHAR(36) CHARACTER SET ascii,
    observed_at DATETIME(6) NOT NULL,
    CONSTRAINT fk_algo_result_assignment FOREIGN KEY(assignment_id,task_version) REFERENCES algo_task_assignment(id,task_version)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='算法节点上报的检测结果';
