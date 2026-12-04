DROP TABLE IF EXISTS `camera_device_group`;
CREATE TABLE camera_device_group (
    device_id BIGINT NOT NULL COMMENT '相机设备',
    group_id BIGINT NOT NULL COMMENT '视频分组',
    PRIMARY KEY (device_id,group_id),
    CONSTRAINT uq_camera_device_single_group UNIQUE (device_id),
    KEY ix_camera_device_group_group (group_id,device_id),
    CONSTRAINT fk_camera_device_group_device FOREIGN KEY (device_id) REFERENCES camera_device(id) ON DELETE CASCADE,
    CONSTRAINT fk_camera_device_group_group FOREIGN KEY (group_id) REFERENCES camera_group(id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='相机设备与视频分组的关系';
