DROP TABLE IF EXISTS `camera_device_source`;
CREATE TABLE camera_device_source (
    source_id BIGINT NOT NULL,
    external_device_key VARCHAR(512) CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_bin NOT NULL,
    device_id BIGINT NOT NULL,
    PRIMARY KEY (source_id,external_device_key),
    KEY ix_camera_device_source_device (device_id,source_id),
    CONSTRAINT fk_camera_device_binding_source FOREIGN KEY (source_id) REFERENCES camera_source(id),
    CONSTRAINT fk_camera_device_binding_device FOREIGN KEY (device_id) REFERENCES camera_device(id) ON DELETE CASCADE
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='来源中的设备身份与本地设备映射';
