-- 在已有库的同一连接内执行，遇错停止并回滚。只改导航字段；角色授权始终沿用原页面 ID。
SET NAMES utf8mb4;
DROP TEMPORARY TABLE IF EXISTS nav_page, nav_guard;
CREATE TEMPORARY TABLE nav_guard (ok TINYINT NOT NULL, CONSTRAINT nav_layout_compatible CHECK (ok=1));
CREATE TEMPORARY TABLE nav_page (PRIMARY KEY (path)) AS
    SELECT path,module_key,parent_id,name,icon,sort_order AS pos FROM sys_menu WHERE FALSE;

START TRANSACTION;
-- 锁定菜单树，避免与后台编辑或另一次升级交错。
SELECT id FROM sys_role WHERE code='SUPER_ADMIN' FOR UPDATE;
SELECT id FROM sys_menu ORDER BY id FOR UPDATE;
SET @video = (SELECT parent_id FROM sys_menu WHERE path='/preview/center'),
    @algorithm = (SELECT parent_id FROM sys_menu WHERE path='/algorithm/tasks'),
    @monitor = (SELECT parent_id FROM sys_menu WHERE path='/monitor/Audit'),
    @system = (SELECT parent_id FROM sys_menu WHERE path='/system/users'),
    @infra = 1300;

INSERT INTO nav_guard SELECT
    (SELECT COUNT(*) FROM sys_menu WHERE type='DIRECTORY' AND parent_id IS NULL AND
      ((id IN (@video,@algorithm) AND navigation_group='BUSINESS') OR
       (id=@monitor AND navigation_group='MONITOR') OR (id=@system AND navigation_group='SYSTEM'))) = 4
    AND NOT EXISTS (SELECT 1 FROM sys_menu WHERE id=@infra AND NOT
      (type='DIRECTORY' AND parent_id IS NULL AND name='基础设施' AND navigation_group='BUSINESS'))
    AND NOT EXISTS (SELECT 1 FROM sys_menu WHERE id<>@infra AND parent_id IS NULL AND name='基础设施');

INSERT INTO nav_page (path,module_key,parent_id,name,icon,pos) VALUES
    ('/preview/center', 'camera', @video, '预览中心', 'monitor', 0),
    ('/camera/manage', 'camera', @video, '相机管理', 'camera', 1),
    ('/camera/status', 'camera', @video, '相机状态', 'chart', 2),
    ('/camera/scopes', 'camera_scope', @video, '相机授权', 'role', 3),
    ('/camera/groups', 'camera', @video, '视频分组', 'department', 4),
    ('/algorithm/tasks', 'algorithm_task', @algorithm, '任务管理', 'operation', 0),
    ('/algorithm/scenarios', 'algorithm_catalog', @algorithm, '场景管理', 'grid', 1),
    ('/algorithm/categories', 'algorithm_category', @algorithm, '分类管理', 'folder', 2),
    ('/monitor/Server', 'server', @infra, '主机与运行环境', 'server', 0),
    ('/monitor/PreviewServiceNodes', 'server', @infra, '预览节点', 'connection', 1),
    ('/storage/manage', 'storage', @infra, '图床存储', 'files', 2),
    ('/monitor/Overview', 'monitor_overview', @monitor, '监控总览', 'chart', 0),
    ('/monitor/OnlineUsers', 'online_user', @monitor, '在线用户', 'users', 1),
    ('/monitor/Audit', 'audit', @monitor, '操作记录', 'audit', 2),
    ('/monitor/security-alerts', 'audit', @monitor, '安全告警', 'warning', 3),
    ('/monitor/Diagnostics', 'diagnostics', @monitor, '诊断日志', 'search', 4),
    ('/monitor/ApiDocs', 'api-docs', @monitor, '接口文档', 'tools', 5),
    ('/system/users', 'user', @system, '用户管理', 'user', 0),
    ('/system/roles', 'role', @system, '角色管理', 'role', 1),
    ('/system/departments', 'department', @system, '部门管理', 'department', 2),
    ('/system/menus', 'menu', @system, '菜单管理', 'menu', 3),
    ('/system/access-query', 'access-query', @system, '权限查询', 'list', 4),
    ('/system/security', 'watermark', @system, '安全设置', 'settings', 5);

-- 遇到自定义路径占用或不同的授权祖先时，保留原树供管理员核对。
INSERT INTO nav_guard SELECT NOT EXISTS (
    SELECT 1 FROM sys_menu m JOIN nav_page p ON p.path=m.path
    WHERE m.type<>'PAGE' OR NOT (m.module_key <=> p.module_key)
       OR NOT ((m.parent_id <=> p.parent_id) OR (p.parent_id=@infra AND m.parent_id <=> @monitor))
);
INSERT INTO nav_guard SELECT NOT EXISTS (
    SELECT 1 FROM sys_menu i JOIN sys_menu d ON d.id=@monitor
    WHERE i.id=@infra AND (i.enabled<>d.enabled OR i.visible<>d.visible)
      AND EXISTS (SELECT 1 FROM sys_menu m JOIN nav_page p ON p.path=m.path
                  WHERE p.parent_id=@infra AND m.parent_id=@monitor)
);

INSERT INTO sys_menu (id,parent_id,name,type,icon,sort_order,navigation_group,visible,enabled)
SELECT @infra,NULL,'基础设施','DIRECTORY','server',20,'BUSINESS',d.visible,d.enabled
FROM sys_menu d WHERE d.id=@monitor AND NOT EXISTS (SELECT 1 FROM sys_menu WHERE id=@infra);

UPDATE sys_menu m JOIN (
    SELECT @video id,'视频管理' name,'video-camera' icon,0 pos UNION ALL
    SELECT @algorithm,'算法管理','analysis',10 UNION ALL
    SELECT @infra,'基础设施','server',20 UNION ALL
    SELECT @monitor,'监控审计','monitor',9000 UNION ALL
    SELECT @system,'系统管理','settings',10000
) d ON m.id=d.id
SET m.name=d.name,m.icon=d.icon,m.sort_order=d.pos,m.version=m.version+1
WHERE BINARY m.name<>BINARY d.name OR NOT (BINARY m.icon <=> BINARY d.icon) OR m.sort_order<>d.pos;

UPDATE sys_menu m JOIN nav_page p ON p.path=m.path
SET m.parent_id=p.parent_id,m.name=p.name,m.icon=p.icon,m.sort_order=p.pos,m.version=m.version+1
WHERE NOT (m.parent_id <=> p.parent_id) OR m.name<>p.name OR NOT (m.icon <=> p.icon) OR m.sort_order<>p.pos;
COMMIT;
DROP TEMPORARY TABLE nav_page, nav_guard;
