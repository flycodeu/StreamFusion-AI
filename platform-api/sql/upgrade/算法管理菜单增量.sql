-- 在已有库安装或更新算法菜单。保留普通角色授权及已有菜单的启用、可见设置。
CREATE TEMPORARY TABLE algo_menu_guard(ok TINYINT NOT NULL CHECK(ok=1));
INSERT INTO algo_menu_guard SELECT EXISTS (
    SELECT 1 FROM sys_role WHERE code = 'SUPER_ADMIN' AND status = 'ENABLED'
) AND NOT EXISTS (
    SELECT 1 FROM sys_menu WHERE
        (id=1200 AND (type<>'DIRECTORY' OR parent_id IS NOT NULL OR name NOT IN ('算法管理','算法场景')))
        OR (id<>1200 AND parent_id IS NULL AND name IN ('算法管理','算法场景'))
        OR (id IN (1202,1107,1201,1203) AND (type<>'PAGE' OR NOT (parent_id <=> 1200) OR NOT (route_name <=> CASE id WHEN 1202 THEN 'AlgorithmTasks' WHEN 1107 THEN 'AlgorithmScenarios' WHEN 1203 THEN 'AlgorithmResults' ELSE 'AlgorithmCategories' END)
            OR NOT (path <=> CASE id WHEN 1202 THEN '/algorithm/tasks' WHEN 1107 THEN '/algorithm/scenarios' WHEN 1203 THEN '/algorithm/recognition-results' ELSE '/algorithm/categories' END)
            OR NOT (component_key <=> CASE id WHEN 1202 THEN '/algorithm/Tasks' WHEN 1107 THEN '/algorithm/Scenarios' WHEN 1203 THEN '/algorithm/Results' ELSE '/algorithm/Categories' END)
            OR NOT (module_key <=> CASE id WHEN 1202 THEN 'algorithm_task' WHEN 1107 THEN 'algorithm_catalog' WHEN 1203 THEN 'algorithm_result' ELSE 'algorithm_category' END)))
        OR (id NOT IN (1202,1107,1201,1203) AND (route_name IN ('AlgorithmTasks','AlgorithmScenarios','AlgorithmCategories','AlgorithmResults')
            OR path IN ('/algorithm/tasks','/algorithm/scenarios','/algorithm/categories','/algorithm/recognition-results')
            OR component_key IN ('/algorithm/Tasks','/algorithm/Scenarios','/algorithm/Categories','/algorithm/Results')
            OR module_key IN ('algorithm_task','algorithm_catalog','algorithm_category','algorithm_result')))
);
-- BEGIN ALGORITHM MENU WRITES
START TRANSACTION;
INSERT INTO sys_menu(id,parent_id,name,type,icon,sort_order,visible,enabled)
SELECT 1200,NULL,'算法管理','DIRECTORY','analysis',10,TRUE,TRUE WHERE NOT EXISTS(SELECT 1 FROM sys_menu WHERE id=1200);
UPDATE sys_menu SET name='算法管理',version=version+1 WHERE id=1200 AND name<>'算法管理';
INSERT INTO sys_menu(id,parent_id,name,type,route_name,path,component_key,module_key,icon,sort_order,visible,enabled)
SELECT p.id,1200,p.name,'PAGE',p.route_name,p.path,p.component_key,p.module_key,p.icon,p.sort_order,TRUE,TRUE FROM (
    SELECT 1202 id,'任务管理' name,'AlgorithmTasks' route_name,'/algorithm/tasks' path,'/algorithm/Tasks' component_key,'algorithm_task' module_key,'operation' icon,0 sort_order
    UNION ALL SELECT 1107,'场景管理','AlgorithmScenarios','/algorithm/scenarios','/algorithm/Scenarios','algorithm_catalog','grid',1
    UNION ALL SELECT 1201,'分类管理','AlgorithmCategories','/algorithm/categories','/algorithm/Categories','algorithm_category','folder',2
    UNION ALL SELECT 1203,'识别结果','AlgorithmResults','/algorithm/recognition-results','/algorithm/Results','algorithm_result','picture',3
) p WHERE NOT EXISTS(SELECT 1 FROM sys_menu m WHERE m.id=p.id);
UPDATE sys_menu SET sort_order=CASE id WHEN 1202 THEN 0 WHEN 1107 THEN 1 WHEN 1203 THEN 3 ELSE 2 END,version=version+1
WHERE id IN (1202,1107,1201,1203) AND sort_order<>CASE id WHEN 1202 THEN 0 WHEN 1107 THEN 1 WHEN 1203 THEN 3 ELSE 2 END;
INSERT INTO sys_role_menu(role_id,menu_id)
SELECT r.id,m.id FROM sys_role r JOIN sys_menu m ON m.id IN (1202,1107,1201,1203)
WHERE r.code='SUPER_ADMIN' AND r.status='ENABLED'
  AND NOT EXISTS(SELECT 1 FROM sys_role_menu rm WHERE rm.role_id=r.id AND rm.menu_id=m.id);
DROP TEMPORARY TABLE algo_menu_guard;
COMMIT;
