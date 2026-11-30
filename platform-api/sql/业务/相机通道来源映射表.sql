DROP TABLE IF EXISTS `camera_channel_source`;
CREATE TABLE camera_channel_source (
    source_id BIGINT NOT NULL,
    external_channel_key VARCHAR(512) CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_bin NOT NULL,
    channel_id BIGINT NOT NULL,
    PRIMARY KEY (source_id,external_channel_key),
    UNIQUE KEY uk_camera_channel_binding_source_channel (source_id,channel_id),
    KEY ix_camera_channel_source_channel (channel_id,source_id),
    CONSTRAINT fk_camera_channel_binding_source FOREIGN KEY (source_id) REFERENCES camera_source(id),
    CONSTRAINT fk_camera_channel_binding_channel FOREIGN KEY (channel_id) REFERENCES camera_channel(id) ON DELETE CASCADE
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='来源中的通道身份与本地通道映射';
