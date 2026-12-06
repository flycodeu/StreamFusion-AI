-- 先执行节点管理目录的两份 CREATE TABLE IF NOT EXISTS 逐表文件。
CREATE TEMPORARY TABLE node_menu_guard(ok TINYINT NOT NULL CHECK(ok=1));
INSERT INTO node_menu_guard SELECT EXISTS (SELECT 1 FROM sys_role WHERE code='SUPER_ADMIN' AND status='ENABLED')
 AND NOT EXISTS (SELECT 1 FROM sys_menu WHERE
    (id=1600 AND (parent_id IS NOT NULL OR type<>'DIRECTORY' OR name<>'节点管理'))
 OR (id<>1600 AND parent_id IS NULL AND name='节点管理')
 OR (id=1601 AND (NOT(parent_id <=> 1600) OR type<>'PAGE' OR NOT(route_name <=> 'NodeRegistry')
    OR NOT(path <=> '/nodes/registry') OR NOT(component_key <=> '/nodes/Registry') OR NOT(module_key <=> 'node_registry')))
 OR (id<>1601 AND (route_name='NodeRegistry' OR path='/nodes/registry' OR component_key='/nodes/Registry' OR module_key='node_registry')));
START TRANSACTION;
INSERT INTO sys_menu(id,parent_id,name,type,icon,sort_order,visible,enabled)
SELECT 1600,NULL,'节点管理','DIRECTORY','connection',11,TRUE,TRUE WHERE NOT EXISTS(SELECT 1 FROM sys_menu WHERE id=1600);
INSERT INTO sys_menu(id,parent_id,name,type,route_name,path,component_key,module_key,icon,sort_order,visible,enabled)
SELECT 1601,1600,'算法节点','PAGE','NodeRegistry','/nodes/registry','/nodes/Registry','node_registry','connection',0,TRUE,TRUE WHERE NOT EXISTS(SELECT 1 FROM sys_menu WHERE id=1601);
UPDATE sys_menu SET name='算法节点' WHERE id=1601 AND name='节点档案';
INSERT INTO sys_role_menu(role_id,menu_id) SELECT id,1601 FROM sys_role r WHERE code='SUPER_ADMIN' AND status='ENABLED'
 AND NOT EXISTS(SELECT 1 FROM sys_role_menu m WHERE m.role_id=r.id AND m.menu_id=1601);
COMMIT;
DROP TEMPORARY TABLE node_menu_guard;
