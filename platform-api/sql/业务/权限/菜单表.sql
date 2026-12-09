SET NAMES utf8mb4;
SET time_zone = '+08:00';
SET FOREIGN_KEY_CHECKS = 1;

DROP TABLE IF EXISTS `sys_menu`;
CREATE TABLE sys_menu (
    id BIGINT NOT NULL COMMENT '雪花ID',
    parent_id BIGINT NULL COMMENT '上级菜单ID',
    name VARCHAR(64) NOT NULL COMMENT '菜单名称',
    type VARCHAR(16) NOT NULL COMMENT '类型：DIRECTORY、PAGE',
    route_name VARCHAR(64) NULL COMMENT '路由名称',
    path VARCHAR(200) NULL COMMENT '路由路径',
    component_key VARCHAR(64) NULL COMMENT '页面文件路径',
    module_key VARCHAR(64) NULL COMMENT '模块键',
    icon VARCHAR(64) NULL COMMENT '图标键',
    sort_order INT NOT NULL DEFAULT 0 COMMENT '排序值',
    navigation_group VARCHAR(16) NOT NULL DEFAULT 'BUSINESS' COMMENT '根导航分区，由系统维护',
    visible BOOLEAN NOT NULL DEFAULT TRUE COMMENT '导航显示标记',
    enabled BOOLEAN NOT NULL DEFAULT TRUE COMMENT '启用标记',
    version BIGINT NOT NULL DEFAULT 0 COMMENT '编辑版本',
    created_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6) COMMENT '创建时间',
    updated_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6) COMMENT '更新时间',
    created_by BIGINT NULL COMMENT '创建人ID',
    updated_by BIGINT NULL COMMENT '更新人ID',
    PRIMARY KEY (id),
    CONSTRAINT uq_menu_route UNIQUE (route_name),
    CONSTRAINT uq_menu_path UNIQUE (path),
    CONSTRAINT fk_menu_parent FOREIGN KEY (parent_id) REFERENCES sys_menu(id),
    CONSTRAINT ck_menu_version CHECK (version >= 0),
    CONSTRAINT ck_menu_navigation_group CHECK (navigation_group IN ('BUSINESS', 'SYSTEM', 'MONITOR')),
    CONSTRAINT ck_menu_shape CHECK (
        (type = 'DIRECTORY' AND route_name IS NULL AND path IS NULL
         AND component_key IS NULL AND module_key IS NULL)
        OR (type = 'PAGE' AND route_name IS NOT NULL AND path IS NOT NULL
         AND component_key IS NOT NULL AND module_key IS NOT NULL)
    )
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='菜单';
CREATE INDEX ix_menu_parent ON sys_menu(parent_id, sort_order, id);

INSERT INTO sys_menu (id, parent_id, name, type, icon, sort_order, navigation_group, visible, enabled)
VALUES
    (1100, NULL, '视频管理', 'DIRECTORY', 'video-camera', 0, 'BUSINESS', TRUE, TRUE),
    (1300, NULL, '基础设施', 'DIRECTORY', 'server', 20, 'BUSINESS', TRUE, TRUE),
    (1008, NULL, '监控审计', 'DIRECTORY', 'monitor', 9000, 'MONITOR', TRUE, TRUE),
    (1001, NULL, '系统管理', 'DIRECTORY', 'settings', 10000, 'SYSTEM', TRUE, TRUE);

INSERT INTO sys_menu (id, parent_id, name, type, route_name, path, component_key, module_key, icon, sort_order, visible, enabled)
VALUES
    (1105, 1100, '预览中心', 'PAGE', 'PreviewCenter', '/preview/center', '/preview/Center', 'camera', 'monitor', 0, TRUE, TRUE),
    (1101, 1100, '相机管理', 'PAGE', 'CameraManage', '/camera/manage', '/camera/Manage', 'camera', 'camera', 1, TRUE, TRUE),
    (1106, 1100, '相机状态', 'PAGE', 'CameraStatus', '/camera/status', '/camera/Status', 'camera', 'chart', 2, TRUE, TRUE),
    (1104, 1100, '相机授权', 'PAGE', 'CameraScopes', '/camera/scopes', '/camera-scope/Manage', 'camera_scope', 'role', 3, TRUE, TRUE),
    (1103, 1100, '视频分组', 'PAGE', 'CameraGroups', '/camera/groups', '/camera-group/Manage', 'camera', 'department', 4, TRUE, TRUE);

-- BEGIN ALGORITHM CATALOG MENU
INSERT INTO sys_menu (id, parent_id, name, type, icon, sort_order, visible, enabled)
VALUES (1200, NULL, '算法管理', 'DIRECTORY', 'analysis', 10, TRUE, TRUE);
INSERT INTO sys_menu (id, parent_id, name, type, route_name, path, component_key, module_key, icon, sort_order, visible, enabled)
VALUES
    (1203, 1200, '识别结果', 'PAGE', 'AlgorithmResults', '/algorithm/recognition-results', '/algorithm/Results', 'algorithm_result', 'picture', 3, TRUE, TRUE),
    (1202, 1200, '任务管理', 'PAGE', 'AlgorithmTasks', '/algorithm/tasks', '/algorithm/Tasks', 'algorithm_task', 'operation', 0, TRUE, TRUE),
    (1107, 1200, '场景管理', 'PAGE', 'AlgorithmScenarios', '/algorithm/scenarios', '/algorithm/Scenarios', 'algorithm_catalog', 'grid', 1, TRUE, TRUE),
    (1201, 1200, '分类管理', 'PAGE', 'AlgorithmCategories', '/algorithm/categories', '/algorithm/Categories', 'algorithm_category', 'folder', 2, TRUE, TRUE);
-- END ALGORITHM CATALOG MENU

INSERT INTO sys_menu (id,parent_id,name,type,icon,sort_order,visible,enabled)
VALUES (1600,NULL,'节点管理','DIRECTORY','connection',11,TRUE,TRUE);
INSERT INTO sys_menu (id,parent_id,name,type,route_name,path,component_key,module_key,icon,sort_order,visible,enabled)
VALUES (1601,1600,'算法节点','PAGE','NodeRegistry','/nodes/registry','/nodes/Registry','node_registry','connection',0,TRUE,TRUE);

INSERT INTO sys_menu (id, parent_id, name, type, route_name, path, component_key, module_key, icon, sort_order, visible, enabled)
VALUES
    (1007, 1300, '主机与运行环境', 'PAGE', 'server', '/monitor/Server', '/monitor/Server', 'server', 'server', 0, TRUE, TRUE),
    (1011, 1300, '预览节点', 'PAGE', 'PreviewServiceNodes', '/monitor/PreviewServiceNodes', '/preview/Nodes', 'server', 'connection', 1, TRUE, TRUE),
    (1013, 1300, '图床存储', 'PAGE', 'StorageManage', '/storage/manage', '/storage/Manage', 'storage', 'files', 2, TRUE, TRUE);

INSERT INTO sys_menu (id, parent_id, name, type, route_name, path, component_key, module_key, icon, sort_order, visible, enabled)
VALUES
    (1014, 1008, '监控总览', 'PAGE', 'MonitorOverview', '/monitor/Overview', '/monitor/Overview', 'monitor_overview', 'chart', 0, TRUE, TRUE),
    (1016, 1008, '在线用户', 'PAGE', 'MonitorOnlineUsers', '/monitor/OnlineUsers', '/monitor/OnlineUsers', 'online_user', 'users', 1, TRUE, TRUE),
    (1006, 1008, '操作记录', 'PAGE', 'audit', '/monitor/Audit', '/monitor/Audit', 'audit', 'audit', 2, TRUE, TRUE),
    (1010, 1008, '诊断日志', 'PAGE', 'MonitorDiagnostics', '/monitor/Diagnostics', '/monitor/Diagnostics', 'diagnostics', 'search', 4, TRUE, TRUE),
    (1009, 1008, '接口文档', 'PAGE', 'MonitorApiDocs', '/monitor/ApiDocs', '/monitor/ApiDocs', 'api-docs', 'tools', 5, TRUE, TRUE);

INSERT INTO sys_menu (id, parent_id, name, type, route_name, path, component_key, module_key, icon, sort_order, visible, enabled)
VALUES
    (1002, 1001, '用户管理', 'PAGE', 'SystemUsers', '/system/users', '/system/User', 'user', 'user', 0, TRUE, TRUE),
    (1003, 1001, '角色管理', 'PAGE', 'SystemRoles', '/system/roles', '/system/Role', 'role', 'role', 1, TRUE, TRUE),
    (1005, 1001, '部门管理', 'PAGE', 'SystemDepartments', '/system/departments', '/system/Department', 'department', 'department', 2, TRUE, TRUE),
    (1004, 1001, '菜单管理', 'PAGE', 'SystemMenus', '/system/menus', '/system/Menu', 'menu', 'menu', 3, TRUE, TRUE),
    (1012, 1001, '权限查询', 'PAGE', 'SystemAccessQuery', '/system/access-query', '/system/AccessQuery', 'access-query', 'list', 4, TRUE, TRUE);

INSERT INTO sys_menu (id, parent_id, name, type, route_name, path, component_key, module_key, icon, sort_order, visible, enabled)
VALUES
    (1015, 1001, '安全设置', 'PAGE', 'SystemWatermark', '/system/security', '/system/Security', 'watermark', 'settings', 5, TRUE, TRUE);
