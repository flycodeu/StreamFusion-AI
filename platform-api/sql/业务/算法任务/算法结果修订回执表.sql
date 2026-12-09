CREATE TABLE IF NOT EXISTS algo_task_result_receipt (
    event_id CHAR(36) CHARACTER SET ascii NOT NULL,
    revision INT NOT NULL,
    operation VARCHAR(24) CHARACTER SET ascii NOT NULL,
    payload_sha256 CHAR(64) CHARACTER SET ascii NOT NULL,
    accepted_at DATETIME(6) NOT NULL,
    PRIMARY KEY (event_id, revision),
    CONSTRAINT fk_algo_result_receipt_event
        FOREIGN KEY (event_id) REFERENCES algo_task_result(event_id),
    CONSTRAINT ck_algo_result_receipt_revision CHECK (revision >= 1)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
