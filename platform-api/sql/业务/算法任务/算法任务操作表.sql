CREATE TABLE algo_task_operation (
    actor_id BIGINT NOT NULL,
    operation_id CHAR(36) CHARACTER SET ascii NOT NULL,
    task_id BIGINT NOT NULL,
    camera_id BIGINT NOT NULL,
    previous_camera_id BIGINT,
    request_sha256 CHAR(64) CHARACTER SET ascii NOT NULL,
    response_json TEXT NOT NULL,
    created_at DATETIME(6) NOT NULL,
    PRIMARY KEY(actor_id,operation_id),
    KEY ix_algo_operation_task(task_id,created_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='任务写入幂等回执';
