-- 已有旧版 algo_node_profile 的数据库升级脚本：清理 simulation_only，补齐协议、凭据、连通探测及审计字段，并同步菜单名称为“算法节点”。

SET @drop_sim = IF(
    EXISTS(SELECT 1 FROM information_schema.COLUMNS WHERE TABLE_SCHEMA=DATABASE() AND TABLE_NAME='algo_node_profile' AND COLUMN_NAME='simulation_only'),
    'ALTER TABLE algo_node_profile DROP COLUMN simulation_only',
    'SELECT 1'
);
PREPARE stmt FROM @drop_sim; EXECUTE stmt; DEALLOCATE PREPARE stmt;

SET @add_proto = IF(
    EXISTS(SELECT 1 FROM information_schema.COLUMNS WHERE TABLE_SCHEMA=DATABASE() AND TABLE_NAME='algo_node_profile' AND COLUMN_NAME='management_protocol'),
    'SELECT 1',
    'ALTER TABLE algo_node_profile ADD COLUMN management_protocol VARCHAR(8) CHARACTER SET ascii NOT NULL DEFAULT ''http'' COMMENT ''管理协议：http、https'' AFTER display_name'
);
PREPARE stmt FROM @add_proto; EXECUTE stmt; DEALLOCATE PREPARE stmt;

SET @add_hash = IF(
    EXISTS(SELECT 1 FROM information_schema.COLUMNS WHERE TABLE_SCHEMA=DATABASE() AND TABLE_NAME='algo_node_profile' AND COLUMN_NAME='access_token_hash'),
    'SELECT 1',
    'ALTER TABLE algo_node_profile ADD COLUMN access_token_hash CHAR(64) CHARACTER SET ascii NULL COMMENT ''接入凭据SHA-256哈希'' AFTER management_port'
);
PREPARE stmt FROM @add_hash; EXECUTE stmt; DEALLOCATE PREPARE stmt;

SET @add_hint = IF(
    EXISTS(SELECT 1 FROM information_schema.COLUMNS WHERE TABLE_SCHEMA=DATABASE() AND TABLE_NAME='algo_node_profile' AND COLUMN_NAME='access_token_hint'),
    'SELECT 1',
    'ALTER TABLE algo_node_profile ADD COLUMN access_token_hint VARCHAR(24) CHARACTER SET ascii NULL COMMENT ''接入凭据脱敏摘要'' AFTER access_token_hash'
);
PREPARE stmt FROM @add_hint; EXECUTE stmt; DEALLOCATE PREPARE stmt;

SET @add_token_at = IF(
    EXISTS(SELECT 1 FROM information_schema.COLUMNS WHERE TABLE_SCHEMA=DATABASE() AND TABLE_NAME='algo_node_profile' AND COLUMN_NAME='token_updated_at'),
    'SELECT 1',
    'ALTER TABLE algo_node_profile ADD COLUMN token_updated_at DATETIME(6) NULL COMMENT ''凭据签发或轮换时间'' AFTER access_token_hint'
);
PREPARE stmt FROM @add_token_at; EXECUTE stmt; DEALLOCATE PREPARE stmt;

SET @add_probe_at = IF(
    EXISTS(SELECT 1 FROM information_schema.COLUMNS WHERE TABLE_SCHEMA=DATABASE() AND TABLE_NAME='algo_node_profile' AND COLUMN_NAME='last_probe_at'),
    'SELECT 1',
    'ALTER TABLE algo_node_profile ADD COLUMN last_probe_at DATETIME(6) NULL COMMENT ''最近连通检测时间'' AFTER token_updated_at'
);
PREPARE stmt FROM @add_probe_at; EXECUTE stmt; DEALLOCATE PREPARE stmt;

SET @add_probe_ok = IF(
    EXISTS(SELECT 1 FROM information_schema.COLUMNS WHERE TABLE_SCHEMA=DATABASE() AND TABLE_NAME='algo_node_profile' AND COLUMN_NAME='last_probe_ok'),
    'SELECT 1',
    'ALTER TABLE algo_node_profile ADD COLUMN last_probe_ok BOOLEAN NULL COMMENT ''最近连通检测结果'' AFTER last_probe_at'
);
PREPARE stmt FROM @add_probe_ok; EXECUTE stmt; DEALLOCATE PREPARE stmt;

SET @add_probe_msg = IF(
    EXISTS(SELECT 1 FROM information_schema.COLUMNS WHERE TABLE_SCHEMA=DATABASE() AND TABLE_NAME='algo_node_profile' AND COLUMN_NAME='last_probe_message'),
    'SELECT 1',
    'ALTER TABLE algo_node_profile ADD COLUMN last_probe_message VARCHAR(255) NULL COMMENT ''最近连通检测摘要'' AFTER last_probe_ok'
);
PREPARE stmt FROM @add_probe_msg; EXECUTE stmt; DEALLOCATE PREPARE stmt;

SET @add_remark = IF(
    EXISTS(SELECT 1 FROM information_schema.COLUMNS WHERE TABLE_SCHEMA=DATABASE() AND TABLE_NAME='algo_node_profile' AND COLUMN_NAME='remark'),
    'SELECT 1',
    'ALTER TABLE algo_node_profile ADD COLUMN remark VARCHAR(255) NULL COMMENT ''备注'' AFTER last_probe_message'
);
PREPARE stmt FROM @add_remark; EXECUTE stmt; DEALLOCATE PREPARE stmt;

SET @add_created = IF(
    EXISTS(SELECT 1 FROM information_schema.COLUMNS WHERE TABLE_SCHEMA=DATABASE() AND TABLE_NAME='algo_node_profile' AND COLUMN_NAME='created_at'),
    'SELECT 1',
    'ALTER TABLE algo_node_profile ADD COLUMN created_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6) COMMENT ''创建时间'' AFTER version'
);
PREPARE stmt FROM @add_created; EXECUTE stmt; DEALLOCATE PREPARE stmt;

SET @add_updated = IF(
    EXISTS(SELECT 1 FROM information_schema.COLUMNS WHERE TABLE_SCHEMA=DATABASE() AND TABLE_NAME='algo_node_profile' AND COLUMN_NAME='updated_at'),
    'SELECT 1',
    'ALTER TABLE algo_node_profile ADD COLUMN updated_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6) COMMENT ''更新时间'' AFTER created_at'
);
PREPARE stmt FROM @add_updated; EXECUTE stmt; DEALLOCATE PREPARE stmt;

SET @add_uq_hash = IF(
    EXISTS(SELECT 1 FROM information_schema.TABLE_CONSTRAINTS WHERE TABLE_SCHEMA=DATABASE() AND TABLE_NAME='algo_node_profile' AND CONSTRAINT_NAME='uq_algo_node_token_hash'),
    'SELECT 1',
    'ALTER TABLE algo_node_profile ADD CONSTRAINT uq_algo_node_token_hash UNIQUE (access_token_hash)'
);
PREPARE stmt FROM @add_uq_hash; EXECUTE stmt; DEALLOCATE PREPARE stmt;

SET @add_ck_proto = IF(
    EXISTS(SELECT 1 FROM information_schema.TABLE_CONSTRAINTS WHERE TABLE_SCHEMA=DATABASE() AND TABLE_NAME='algo_node_profile' AND CONSTRAINT_NAME='ck_algo_node_protocol'),
    'SELECT 1',
    'ALTER TABLE algo_node_profile ADD CONSTRAINT ck_algo_node_protocol CHECK (management_protocol IN (''http'', ''https''))'
);
PREPARE stmt FROM @add_ck_proto; EXECUTE stmt; DEALLOCATE PREPARE stmt;

SET @add_ck_ver = IF(
    EXISTS(SELECT 1 FROM information_schema.TABLE_CONSTRAINTS WHERE TABLE_SCHEMA=DATABASE() AND TABLE_NAME='algo_node_profile' AND CONSTRAINT_NAME='ck_algo_node_version'),
    'SELECT 1',
    'ALTER TABLE algo_node_profile ADD CONSTRAINT ck_algo_node_version CHECK (version >= 1)'
);
PREPARE stmt FROM @add_ck_ver; EXECUTE stmt; DEALLOCATE PREPARE stmt;

UPDATE sys_menu SET name='算法节点' WHERE id=1601 AND name='节点档案';
