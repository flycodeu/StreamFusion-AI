-- 在已备份的现有库执行。先检查父目录、超级角色及页面标识，碰撞时中止。
CREATE TEMPORARY TABLE watermark_upgrade_guard(ok TINYINT NOT NULL CHECK(ok=1));
INSERT INTO watermark_upgrade_guard SELECT
  EXISTS(SELECT 1 FROM sys_role WHERE code='SUPER_ADMIN' AND status='ENABLED')
  AND EXISTS(SELECT 1 FROM sys_menu WHERE id=1001 AND type='DIRECTORY' AND navigation_group='SYSTEM')
  AND NOT EXISTS(SELECT 1 FROM sys_menu WHERE id<>1015 AND
    (route_name='SystemWatermark' OR path='/system/security' OR component_key='/system/Security' OR module_key='watermark'))
  AND NOT EXISTS(SELECT 1 FROM sys_menu WHERE id=1015 AND NOT
    (parent_id <=> 1001 AND type='PAGE' AND route_name <=> 'SystemWatermark' AND path <=> '/system/security'
     AND component_key <=> '/system/Security' AND module_key <=> 'watermark'));
DROP TEMPORARY TABLE watermark_upgrade_guard;

CREATE TABLE IF NOT EXISTS sys_watermark_policy (
    id BIGINT NOT NULL PRIMARY KEY COMMENT '平台唯一策略 ID，固定为 1',
    visible BOOLEAN NOT NULL DEFAULT TRUE COMMENT '显示账号与 IP 水印',
    full_ip BOOLEAN NOT NULL DEFAULT FALSE COMMENT '显示完整 IP 地址',
    version BIGINT NOT NULL DEFAULT 0 COMMENT '策略更新并发版本',
    CONSTRAINT ck_watermark_singleton CHECK (id = 1 AND version >= 0)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='平台水印策略';

-- 兼容已建表但缺少列注释的版本，保留策略值和主键。
SET @watermark_comments_sql = IF(EXISTS(
    SELECT 1 FROM information_schema.columns WHERE table_schema=DATABASE()
    AND table_name='sys_watermark_policy' AND column_name IN ('id','visible','full_ip','version') AND column_comment=''
), 'ALTER TABLE sys_watermark_policy MODIFY COLUMN id BIGINT NOT NULL COMMENT ''平台唯一策略 ID，固定为 1'', MODIFY COLUMN visible BOOLEAN NOT NULL DEFAULT TRUE COMMENT ''显示账号与 IP 水印'', MODIFY COLUMN full_ip BOOLEAN NOT NULL DEFAULT FALSE COMMENT ''显示完整 IP 地址'', MODIFY COLUMN version BIGINT NOT NULL DEFAULT 0 COMMENT ''策略更新并发版本''', 'SELECT 1');
PREPARE watermark_comments FROM @watermark_comments_sql;
EXECUTE watermark_comments;
DEALLOCATE PREPARE watermark_comments;

INSERT INTO sys_watermark_policy (id)
SELECT 1 WHERE NOT EXISTS (SELECT 1 FROM sys_watermark_policy WHERE id = 1);

START TRANSACTION;
INSERT INTO sys_menu (id,parent_id,name,type,route_name,path,component_key,module_key,icon,sort_order,visible,enabled)
SELECT 1015,1001,'安全设置','PAGE','SystemWatermark','/system/security','/system/Security','watermark','settings',5,TRUE,TRUE
WHERE NOT EXISTS (SELECT 1 FROM sys_menu WHERE id=1015 AND parent_id=1001 AND type='PAGE'
  AND path='/system/security' AND route_name='SystemWatermark' AND component_key='/system/Security' AND module_key='watermark');
INSERT INTO sys_role_menu (role_id,menu_id)
SELECT r.id,m.id FROM sys_role r CROSS JOIN sys_menu m WHERE r.code='SUPER_ADMIN'
  AND m.id=1015 AND m.type='PAGE' AND m.module_key='watermark' AND m.component_key='/system/Security'
  AND NOT EXISTS (SELECT 1 FROM sys_role_menu rm WHERE rm.role_id=r.id AND rm.menu_id=m.id);
COMMIT;
