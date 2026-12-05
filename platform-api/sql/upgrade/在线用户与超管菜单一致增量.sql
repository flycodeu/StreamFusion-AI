-- 在已备份的现有库执行：新增监控面板「在线用户」菜单、活跃会话索引，并清理普通角色历史误绑定的仅超管菜单。
SET @monitor_dir_id = (
  SELECT id FROM sys_menu
  WHERE type = 'DIRECTORY' AND navigation_group = 'MONITOR'
  ORDER BY id = 1008 DESC, id ASC
  LIMIT 1
);

CREATE TEMPORARY TABLE online_user_upgrade_guard(ok TINYINT NOT NULL CHECK(ok=1));
INSERT INTO online_user_upgrade_guard SELECT
  EXISTS(SELECT 1 FROM sys_role WHERE code='SUPER_ADMIN' AND status='ENABLED')
  AND (@monitor_dir_id IS NOT NULL)
  AND NOT EXISTS(SELECT 1 FROM sys_menu WHERE id<>1016 AND
    (route_name='MonitorOnlineUsers' OR path='/monitor/OnlineUsers' OR component_key='/monitor/OnlineUsers' OR module_key='online_user'))
  AND NOT EXISTS(SELECT 1 FROM sys_menu WHERE id=1016 AND NOT
    (parent_id <=> @monitor_dir_id AND type='PAGE' AND route_name <=> 'MonitorOnlineUsers' AND path <=> '/monitor/OnlineUsers'
     AND component_key <=> '/monitor/OnlineUsers' AND module_key <=> 'online_user'));
DROP TEMPORARY TABLE online_user_upgrade_guard;

SET @sf_idx_sql = (
  SELECT IF(
    EXISTS(
      SELECT 1 FROM information_schema.STATISTICS
      WHERE TABLE_SCHEMA = DATABASE()
        AND TABLE_NAME = 'sys_login_record'
        AND INDEX_NAME = 'ix_login_record_active'
    ),
    'SELECT 1',
    'ALTER TABLE sys_login_record ADD INDEX ix_login_record_active (end_reason, last_activity_at, id)'
  )
);
PREPARE sf_stmt FROM @sf_idx_sql;
EXECUTE sf_stmt;
DEALLOCATE PREPARE sf_stmt;

START TRANSACTION;
INSERT INTO sys_menu (id,parent_id,name,type,route_name,path,component_key,module_key,icon,sort_order,visible,enabled)
SELECT 1016,@monitor_dir_id,'在线用户','PAGE','MonitorOnlineUsers','/monitor/OnlineUsers','/monitor/OnlineUsers','online_user','user',7,TRUE,TRUE
WHERE NOT EXISTS (SELECT 1 FROM sys_menu WHERE id=1016 AND parent_id=@monitor_dir_id AND type='PAGE'
  AND path='/monitor/OnlineUsers' AND route_name='MonitorOnlineUsers' AND component_key='/monitor/OnlineUsers' AND module_key='online_user');

INSERT INTO sys_role_menu (role_id,menu_id)
SELECT r.id,m.id FROM sys_role r CROSS JOIN sys_menu m WHERE r.code='SUPER_ADMIN'
  AND m.id=1016 AND m.type='PAGE' AND m.module_key='online_user' AND m.component_key='/monitor/OnlineUsers'
  AND NOT EXISTS (SELECT 1 FROM sys_role_menu rm WHERE rm.role_id=r.id AND rm.menu_id=m.id);

DELETE rm
FROM sys_role_menu rm
JOIN sys_role r ON r.id = rm.role_id
JOIN sys_menu m ON m.id = rm.menu_id
WHERE r.code <> 'SUPER_ADMIN'
  AND (
    m.module_key = 'watermark'
    OR m.component_key IN ('/system/Security', '/monitor/SecurityAlerts')
    OR LOWER(m.path) IN ('/system/security', '/monitor/security-alerts')
  );
COMMIT;
