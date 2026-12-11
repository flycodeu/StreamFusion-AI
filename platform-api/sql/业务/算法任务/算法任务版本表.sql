CREATE TABLE algo_task_version (
    task_id BIGINT NOT NULL,
    task_version BIGINT NOT NULL,
    camera_id BIGINT NOT NULL,
    stream_profile_id BIGINT,
    target_node_id VARCHAR(64) CHARACTER SET ascii,
    config_json MEDIUMTEXT NOT NULL,
    published_by BIGINT NOT NULL,
    published_at DATETIME(6) NOT NULL,
    PRIMARY KEY(task_id,task_version),
    CONSTRAINT fk_algo_version_task FOREIGN KEY(task_id) REFERENCES algo_task(id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='发布时冻结的任务配置';
