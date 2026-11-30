SET NAMES utf8mb4;
SET time_zone = '+08:00';
SET FOREIGN_KEY_CHECKS = 1;

DROP TABLE IF EXISTS `camera_profile_locator`;
CREATE TABLE camera_profile_locator (
 profile_id BIGINT NOT NULL, source_id BIGINT NOT NULL,
 locator_kind VARCHAR(64) NOT NULL, endpoint_purpose VARCHAR(16) NOT NULL,
 config_ciphertext VARBINARY(16384) NOT NULL, config_nonce BINARY(12) NOT NULL,
 config_tag BINARY(16) NOT NULL, config_key_id VARCHAR(64) NOT NULL,
 identity_digest BINARY(32) NOT NULL,
 created_at DATETIME(6) NOT NULL, updated_at DATETIME(6) NOT NULL,
 PRIMARY KEY(profile_id), UNIQUE(source_id,identity_digest),
 CONSTRAINT fk_camera_locator_source FOREIGN KEY(source_id) REFERENCES camera_source(id),
 CONSTRAINT fk_camera_locator_profile FOREIGN KEY(source_id,profile_id) REFERENCES camera_stream_profile(source_id,id),
 CONSTRAINT fk_camera_locator_endpoint FOREIGN KEY(source_id,endpoint_purpose) REFERENCES camera_source_endpoint(source_id,purpose),
 CONSTRAINT ck_camera_locator_configuration CHECK(OCTET_LENGTH(config_ciphertext)>0 AND CHAR_LENGTH(config_key_id)>0)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='Profile持久定位：加密驱动配置，不保存平台临时播放地址';
