CREATE TABLE IF NOT EXISTS sys_watermark_policy (
    id BIGINT NOT NULL PRIMARY KEY COMMENT '平台唯一策略 ID，固定为 1',
    visible BOOLEAN NOT NULL DEFAULT TRUE COMMENT '显示账号与 IP 水印',
    full_ip BOOLEAN NOT NULL DEFAULT FALSE COMMENT '显示完整 IP 地址',
    version BIGINT NOT NULL DEFAULT 0 COMMENT '策略更新并发版本',
    CONSTRAINT ck_watermark_singleton CHECK (id = 1 AND version >= 0)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='平台水印策略';

INSERT INTO sys_watermark_policy (id)
SELECT 1 WHERE NOT EXISTS (SELECT 1 FROM sys_watermark_policy WHERE id = 1);
