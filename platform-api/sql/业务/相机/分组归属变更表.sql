CREATE TABLE camera_group_history (
    id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
    subject_kind VARCHAR(8) CHARACTER SET ascii NOT NULL,
    subject_id BIGINT NOT NULL,
    target_id BIGINT,
    effective_at DATETIME(6) NOT NULL,
    CONSTRAINT ck_camera_history_kind CHECK(subject_kind IN ('DEVICE','GROUP')),
    INDEX ix_camera_history_time(subject_kind,subject_id,effective_at,id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='设备直属分组及分组父级的生效历史';
