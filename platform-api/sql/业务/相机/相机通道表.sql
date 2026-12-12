SET NAMES utf8mb4;
SET time_zone = '+08:00';
SET FOREIGN_KEY_CHECKS = 1;

DROP TABLE IF EXISTS `camera_channel`;
CREATE TABLE camera_channel (
    id BIGINT NOT NULL COMMENT '稳定通道ID',
    source_id BIGINT NOT NULL COMMENT '默认登记接入源ID',
    device_id BIGINT NOT NULL COMMENT '通道所属本地设备',
    default_preview_profile_id BIGINT NULL COMMENT '明确选定的本通道默认码流',
    name VARCHAR(128) NOT NULL COMMENT '本地相机名称',
    source_name VARCHAR(128) NULL COMMENT '来源通道名称',
    remark VARCHAR(500) NULL COMMENT '本地备注，不含秘密',
    recording_allowed TINYINT(1) NOT NULL DEFAULT 0 COMMENT '允许算法告警录像，默认关闭',
    lifecycle VARCHAR(24) NOT NULL DEFAULT 'PENDING_ASSIGNMENT' COMMENT 'PENDING_ASSIGNMENT/ENABLED/DISABLED',
    mapping_origin VARCHAR(16) NOT NULL COMMENT 'MANUAL/ADAPTER',
    catalog_observed_at DATETIME(6) NULL COMMENT '目录可靠观测时间，Asia/Shanghai',
    version BIGINT NOT NULL DEFAULT 0 COMMENT '资产编辑版本',
    created_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6) COMMENT '创建时间，Asia/Shanghai',
    updated_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6) COMMENT '编辑更新时间，Asia/Shanghai',
    created_by BIGINT NULL COMMENT '创建人ID',
    updated_by BIGINT NULL COMMENT '编辑人ID',
    PRIMARY KEY (id),
    KEY ix_camera_channel_device (device_id,id),
    KEY ix_camera_channel_lifecycle (lifecycle,id),
    KEY ix_camera_channel_created (created_at,id),
    CONSTRAINT fk_camera_channel_source FOREIGN KEY (source_id) REFERENCES camera_source(id),
    CONSTRAINT fk_camera_channel_device FOREIGN KEY (device_id) REFERENCES camera_device(id),
    CONSTRAINT ck_camera_channel_version CHECK (version>=0),
    CONSTRAINT ck_camera_channel_mapping CHECK (mapping_origin IN ('MANUAL','ADAPTER')),
    CONSTRAINT ck_camera_channel_lifecycle CHECK (lifecycle IN ('PENDING_ASSIGNMENT','ENABLED','DISABLED'))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='设备视频通道';

-- DEFERRED CONSTRAINT
ALTER TABLE camera_channel ADD CONSTRAINT fk_camera_default_profile FOREIGN KEY (id,default_preview_profile_id) REFERENCES camera_stream_profile(channel_id,id);
