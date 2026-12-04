-- StreamFusion AI / P0-01  场景目录按编码对接。适用于已有场景表的 57/58 表库；已完成可重放。
-- 先备份，停止旧服务写入，在选定库的同一连接中执行整个文件并开启遇错停止。
-- 运行账号需要业务表 ALTER/RENAME、创建表和会话临时表等升级权限。完成标志为最后一项 scenario_catalog = READY。
-- 本脚本保留所有场景行、说明、草稿、分类、版本、审计和历史发布引用。三张旧表统一改名为 legacy_algo_*。
SET NAMES utf8mb4;
SET time_zone = '+08:00';
DROP TEMPORARY TABLE IF EXISTS tmp_sf_scene_code_upgrade;
CREATE TEMPORARY TABLE tmp_sf_scene_code_upgrade (
    stage VARCHAR(24) NOT NULL,
    ready TINYINT NOT NULL,
    CONSTRAINT ck_scene_code_source CHECK (stage <> 'source' OR ready = 1),
    CONSTRAINT ck_scene_code_archive CHECK (stage <> 'archive' OR ready = 1),
    CONSTRAINT ck_scene_code_menu CHECK (stage <> 'menu' OR ready = 1),
    CONSTRAINT ck_scene_code_category CHECK (stage <> 'category' OR ready = 1)
);

-- 先确认目标库、三张旧表/历史表状态与历史外键。重名、缺表或自行改过的关联先核对，避免改错表。
INSERT INTO tmp_sf_scene_code_upgrade VALUES ('source',
    (SELECT COUNT(*)=10 FROM information_schema.COLUMNS WHERE TABLE_SCHEMA=DATABASE()
       AND TABLE_NAME='algo_scenario' AND COLUMN_NAME IN ('id','scenario_code','name','category','enabled',
            'version','created_by','updated_by','created_at','updated_at')));
SET @old_tables = (SELECT COUNT(*) FROM information_schema.TABLES WHERE TABLE_SCHEMA=DATABASE()
    AND TABLE_NAME IN ('algo_model_version','algo_plugin_version','algo_scenario_release'));
SET @archive_tables = (SELECT COUNT(*) FROM information_schema.TABLES WHERE TABLE_SCHEMA=DATABASE()
    AND TABLE_NAME IN ('legacy_algo_model_version','legacy_algo_plugin_version','legacy_algo_scenario_release'));
SET @legacy_columns = (SELECT COUNT(*) FROM information_schema.COLUMNS WHERE TABLE_SCHEMA=DATABASE()
    AND TABLE_NAME='algo_scenario' AND COLUMN_NAME IN ('description','release_draft'));
SET @history_prefix = IF(@old_tables=3, '', 'legacy_');
SET @history_keys = (SELECT COUNT(DISTINCT COLUMN_NAME) FROM information_schema.KEY_COLUMN_USAGE
    WHERE TABLE_SCHEMA=DATABASE() AND TABLE_NAME=CONCAT(@history_prefix, 'algo_scenario_release')
      AND REFERENCED_TABLE_SCHEMA=DATABASE() AND REFERENCED_COLUMN_NAME='id' AND (
          (COLUMN_NAME='scenario_id' AND REFERENCED_TABLE_NAME='algo_scenario')
       OR (COLUMN_NAME='model_version_id' AND REFERENCED_TABLE_NAME=CONCAT(@history_prefix,'algo_model_version'))
       OR (COLUMN_NAME='plugin_version_id' AND REFERENCED_TABLE_NAME=CONCAT(@history_prefix,'algo_plugin_version'))));
INSERT INTO tmp_sf_scene_code_upgrade VALUES ('archive',
    (@old_tables=3 AND @archive_tables=0 AND @history_keys=3 AND @legacy_columns=2)
    OR (@old_tables=0 AND @archive_tables=3 AND @history_keys=3 AND @legacy_columns=2)
    OR (@old_tables=0 AND @archive_tables=0 AND @legacy_columns=0));

-- 已安装 P0-01 的库，两种旧布局均沿用原场景 PAGE 及角色授权。
SET NAMES utf8mb4;
SET time_zone = '+08:00';
START TRANSACTION;

-- 与平台的菜单编辑事务使用同一把锁。
SET @catalog_menu_writer = NULL;
SELECT id INTO @catalog_menu_writer FROM sys_role
WHERE code='SUPER_ADMIN' AND status='ENABLED' FOR UPDATE;

SET @catalog_menu_action = (
    SELECT CASE
        WHEN page.parent_id=1200 AND page.name='场景管理'
             AND folder.parent_id IS NULL AND folder.type='DIRECTORY'
             AND folder.navigation_group='BUSINESS' AND folder.name='算法场景' THEN 'READY'
        WHEN folder.id IS NULL AND (
            (page.parent_id IS NULL AND page.name='算法场景') OR
            (page.name='场景管理' AND parent.id=1100 AND parent.parent_id IS NULL
             AND parent.type='DIRECTORY' AND parent.navigation_group='BUSINESS')
        ) THEN 'MOVE'
    END
    FROM sys_menu AS page
    LEFT JOIN sys_menu AS parent ON parent.id=page.parent_id
    LEFT JOIN sys_menu AS folder ON folder.id=1200
    WHERE @catalog_menu_writer IS NOT NULL AND page.id=1107 AND page.type='PAGE'
      AND CAST(page.route_name AS BINARY)='AlgorithmScenarios'
      AND CAST(page.path AS BINARY)='/algorithm/scenarios'
      AND CAST(page.component_key AS BINARY)='/algorithm/Scenarios'
      AND CAST(page.module_key AS BINARY)='algorithm_catalog' AND page.navigation_group='BUSINESS'
      AND NOT EXISTS (SELECT 1 FROM sys_menu WHERE parent_id IS NULL AND name='算法场景'
                      AND id NOT IN (1107,1200))
);

INSERT INTO sys_menu(id,parent_id,name,type,icon,sort_order,navigation_group,visible,enabled)
SELECT 1200,NULL,'算法场景','DIRECTORY','analysis',10,'BUSINESS',TRUE,TRUE
WHERE @catalog_menu_action='MOVE';

-- 在事务内核对目录实际状态，客户端在语句之间查询执行信息也能继续迁移。
SET @catalog_folder_ready = EXISTS (
    SELECT 1 FROM sys_menu WHERE id=1200 AND parent_id IS NULL
      AND type='DIRECTORY' AND name='算法场景' AND navigation_group='BUSINESS'
      AND route_name IS NULL AND path IS NULL AND component_key IS NULL AND module_key IS NULL
);

UPDATE sys_menu AS page
LEFT JOIN sys_menu AS parent ON parent.id=page.parent_id AND parent.id=1100
SET page.parent_id=1200,
    page.name='场景管理',
    page.icon=CASE WHEN parent.id=1100 AND page.icon='monitor' THEN 'analysis' ELSE page.icon END,
    page.sort_order=CASE WHEN (parent.id=1100 AND page.sort_order=5)
                              OR (parent.id IS NULL AND page.sort_order=10) THEN 0 ELSE page.sort_order END,
    page.enabled=page.enabled AND COALESCE(parent.enabled,TRUE),
    page.visible=page.visible AND COALESCE(parent.visible,TRUE),
    page.version=page.version+1,
    page.updated_at=CURRENT_TIMESTAMP(6)
WHERE page.id=1107 AND @catalog_menu_action='MOVE' AND @catalog_folder_ready;

-- 只有完整布局可以提交，已有自定义布局交由管理员核对。
SET @catalog_menu_ok = COALESCE(@catalog_menu_action IN ('READY','MOVE'),FALSE)
    AND @catalog_folder_ready AND EXISTS (
        SELECT 1 FROM sys_menu WHERE id=1107 AND parent_id=1200 AND type='PAGE'
          AND name='场景管理' AND navigation_group='BUSINESS'
          AND CAST(route_name AS BINARY)='AlgorithmScenarios'
          AND CAST(path AS BINARY)='/algorithm/scenarios'
          AND CAST(component_key AS BINARY)='/algorithm/Scenarios'
          AND CAST(module_key AS BINARY)='algorithm_catalog'
    );
SET @catalog_menu_finish = IF(@catalog_menu_ok,'COMMIT','ROLLBACK');
PREPARE finish_catalog_menu FROM @catalog_menu_finish;
EXECUTE finish_catalog_menu;
DEALLOCATE PREPARE finish_catalog_menu;
SELECT IF(@catalog_menu_ok,'READY','REVIEW_REQUIRED') AS algorithm_scenarios_menu;

INSERT INTO tmp_sf_scene_code_upgrade VALUES ('menu', COALESCE(@catalog_menu_ok,0));

SET @had_category_table = EXISTS (SELECT 1 FROM information_schema.TABLES
    WHERE TABLE_SCHEMA=DATABASE() AND TABLE_NAME='algo_scenario_category');
CREATE TABLE IF NOT EXISTS algo_scenario_category (
    id BIGINT NOT NULL,
    code VARCHAR(32) NOT NULL,
    name VARCHAR(64) NOT NULL,
    version BIGINT NOT NULL DEFAULT 0,
    PRIMARY KEY (id),
    CONSTRAINT uq_algo_category_code UNIQUE (code),
    CONSTRAINT uq_algo_category_name UNIQUE (name),
    CONSTRAINT ck_algo_category_version CHECK (version >= 0)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='算法场景分类';

-- Seed an empty catalog once. Replaying an upgrade must preserve renamed or removed categories.
INSERT INTO algo_scenario_category (id,code,name)
SELECT seed.id,seed.code,seed.name FROM (
    SELECT 1 AS id,'PPE' AS code,'劳动防护' AS name
    UNION ALL SELECT 2,'AREA_BEHAVIOR','区域与行为'
    UNION ALL SELECT 3,'ENVIRONMENT','环境监测'
    UNION ALL SELECT 4,'OBJECT_DETECTION','目标检测'
    UNION ALL SELECT 5,'OTHER','其他'
) AS seed
WHERE NOT EXISTS (SELECT 1 FROM algo_scenario_category)
  AND (NOT @had_category_table OR EXISTS (SELECT 1 FROM information_schema.TABLE_CONSTRAINTS
      WHERE CONSTRAINT_SCHEMA=DATABASE() AND TABLE_NAME='algo_scenario'
        AND CONSTRAINT_NAME='ck_algo_scenario_category' AND CONSTRAINT_TYPE='CHECK'));

-- 先安装分类逐表文件，并将场景页面迁入目录 1200。升级期间暂停应用写入。
SET NAMES utf8mb4;
SET time_zone = '+08:00';

SET @category_page_ok = EXISTS (
    SELECT 1 FROM sys_menu AS folder JOIN sys_menu AS scene ON scene.parent_id=folder.id
    WHERE folder.id=1200 AND folder.parent_id IS NULL AND folder.type='DIRECTORY' AND folder.name='算法场景'
      AND scene.id=1107 AND scene.type='PAGE' AND BINARY scene.module_key='algorithm_catalog'
) AND EXISTS (SELECT 1 FROM sys_role WHERE code='SUPER_ADMIN' AND status='ENABLED')
  AND NOT EXISTS (SELECT 1 FROM sys_menu WHERE id<>1201 AND (
      route_name='AlgorithmCategories' OR path='/algorithm/categories' OR component_key='/algorithm/Categories'
      OR module_key='algorithm_category' OR (parent_id=1200 AND name='分类管理')))
  AND NOT EXISTS (SELECT 1 FROM sys_menu WHERE id=1201 AND NOT (
      parent_id<=>1200 AND type='PAGE' AND name='分类管理' AND BINARY route_name<=>'AlgorithmCategories'
      AND BINARY path<=>'/algorithm/categories' AND BINARY component_key<=>'/algorithm/Categories'
      AND BINARY module_key<=>'algorithm_category'));

SET @old_category_check = EXISTS (SELECT 1 FROM information_schema.TABLE_CONSTRAINTS
    WHERE CONSTRAINT_SCHEMA=DATABASE() AND TABLE_NAME='algo_scenario'
      AND CONSTRAINT_NAME='ck_algo_scenario_category' AND CONSTRAINT_TYPE='CHECK');
-- 按实际外键关系判断，兼容旧 CHECK、仅缺外键、两者并存和重放。
SELECT COUNT(*), COALESCE(SUM(key_columns=1 AND matches_category=1),0)
INTO @category_keys, @valid_category_keys
FROM (
    SELECT CONSTRAINT_NAME, COUNT(*) AS key_columns,
           MAX(COLUMN_NAME='category' AND REFERENCED_TABLE_SCHEMA=DATABASE()
               AND REFERENCED_TABLE_NAME='algo_scenario_category' AND REFERENCED_COLUMN_NAME='code') AS matches_category
    FROM information_schema.KEY_COLUMN_USAGE
    WHERE TABLE_SCHEMA=DATABASE() AND TABLE_NAME='algo_scenario' AND REFERENCED_TABLE_NAME IS NOT NULL
    GROUP BY CONSTRAINT_NAME HAVING MAX(COLUMN_NAME='category')=1
) AS category_references;
SET @category_data_ok = NOT EXISTS (
    SELECT 1 FROM algo_scenario AS s LEFT JOIN algo_scenario_category AS c ON c.code=s.category WHERE c.id IS NULL);
SET @can_install_category_key = @category_page_ok AND @category_data_ok AND @category_keys=@valid_category_keys;
SET @category_ddl = IF(@can_install_category_key AND (@old_category_check OR @category_keys=0),
    CONCAT('ALTER TABLE algo_scenario ', CONCAT_WS(', ',
        IF(@old_category_check,'DROP CHECK ck_algo_scenario_category',NULL),
        IF(@category_keys=0,'ADD CONSTRAINT fk_algo_scenario_category FOREIGN KEY (category) REFERENCES algo_scenario_category(code)',NULL))),
    'DO 0');
PREPARE category_ddl FROM @category_ddl;
EXECUTE category_ddl;
DEALLOCATE PREPARE category_ddl;

SET @category_fk_ready = @can_install_category_key AND EXISTS (SELECT 1 FROM information_schema.KEY_COLUMN_USAGE
    WHERE TABLE_SCHEMA=DATABASE() AND TABLE_NAME='algo_scenario' AND COLUMN_NAME='category'
      AND REFERENCED_TABLE_SCHEMA=DATABASE() AND REFERENCED_TABLE_NAME='algo_scenario_category' AND REFERENCED_COLUMN_NAME='code')
  AND NOT EXISTS (SELECT 1 FROM information_schema.TABLE_CONSTRAINTS WHERE CONSTRAINT_SCHEMA=DATABASE()
      AND TABLE_NAME='algo_scenario' AND CONSTRAINT_NAME='ck_algo_scenario_category');

START TRANSACTION;
SET @category_super = NULL;
SELECT id INTO @category_super FROM sys_role WHERE code='SUPER_ADMIN' AND status='ENABLED' FOR UPDATE;
INSERT INTO sys_menu(id,parent_id,name,type,route_name,path,component_key,module_key,icon,sort_order,visible,enabled)
SELECT 1201,1200,'分类管理','PAGE','AlgorithmCategories','/algorithm/categories','/algorithm/Categories',
       'algorithm_category','menu',1,TRUE,TRUE
WHERE @category_page_ok AND @category_fk_ready AND @category_super IS NOT NULL
  AND NOT EXISTS (SELECT 1 FROM sys_menu WHERE id=1201);
INSERT INTO sys_role_menu(role_id,menu_id)
SELECT @category_super,id FROM sys_menu
WHERE id=1201 AND parent_id=1200 AND type='PAGE' AND BINARY module_key='algorithm_category'
  AND @category_page_ok AND @category_fk_ready AND @category_super IS NOT NULL
  AND NOT EXISTS (SELECT 1 FROM sys_role_menu WHERE role_id=@category_super AND menu_id=1201);
SET @category_ready = @category_page_ok AND @category_fk_ready AND EXISTS (
    SELECT 1 FROM sys_role_menu WHERE role_id=@category_super AND menu_id=1201);
SET @category_finish = IF(@category_ready,'COMMIT','ROLLBACK');
PREPARE category_finish FROM @category_finish;
EXECUTE category_finish;
DEALLOCATE PREPARE category_finish;
SELECT IF(@category_ready,'READY','REVIEW_REQUIRED') AS scenario_categories;

INSERT INTO tmp_sf_scene_code_upgrade VALUES ('category', COALESCE(@category_ready,0));

-- 单条 RENAME TABLE 原子地更名，不做 SELECT/INSERT 拷贝。关联的 InnoDB 外键随表名更新。
SET @archive_sql = IF(@old_tables=3,
    'RENAME TABLE algo_model_version TO legacy_algo_model_version, algo_plugin_version TO legacy_algo_plugin_version, algo_scenario_release TO legacy_algo_scenario_release',
    'DO 0');
PREPARE archive_catalog FROM @archive_sql;
EXECUTE archive_catalog;
DEALLOCATE PREPARE archive_catalog;
DROP TEMPORARY TABLE tmp_sf_scene_code_upgrade;
SELECT 'READY' AS scenario_catalog, DATABASE() AS upgraded_database;
