CREATE TABLE algo_scenario (
    id BIGINT NOT NULL,
    scenario_code VARCHAR(128) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    name VARCHAR(64) NOT NULL,
    category VARCHAR(32) NOT NULL,
    enabled BOOLEAN NOT NULL DEFAULT TRUE,
    version BIGINT NOT NULL DEFAULT 0,
    created_by BIGINT NOT NULL,
    updated_by BIGINT NOT NULL,
    created_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    updated_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    PRIMARY KEY (id),
    CONSTRAINT uq_algo_scenario_code UNIQUE (scenario_code),
    CONSTRAINT fk_algo_scenario_category FOREIGN KEY (category) REFERENCES algo_scenario_category(code),
    CONSTRAINT ck_algo_scenario_version CHECK (version >= 0)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='算法场景目录';
CREATE INDEX ix_algo_scenario_updated ON algo_scenario(updated_at, id);

-- BEGIN ALGORITHM CATALOG MENU
-- Install the business directory and its child pages after both catalog tables exist.
START TRANSACTION;
INSERT INTO sys_menu(id,parent_id,name,type,route_name,path,component_key,module_key,icon,sort_order,visible,enabled)
VALUES (1200,NULL,'算法场景','DIRECTORY',NULL,NULL,NULL,NULL,'analysis',10,TRUE,TRUE),
       (1107,1200,'场景管理','PAGE','AlgorithmScenarios','/algorithm/scenarios','/algorithm/Scenarios','algorithm_catalog','analysis',0,TRUE,TRUE),
       (1201,1200,'分类管理','PAGE','AlgorithmCategories','/algorithm/categories','/algorithm/Categories','algorithm_category','menu',1,TRUE,TRUE);
INSERT INTO sys_role_menu(role_id,menu_id)
SELECT r.id,m.id FROM sys_role r JOIN sys_menu m ON m.id IN (1107,1201)
WHERE r.code='SUPER_ADMIN' AND r.status='ENABLED';
COMMIT;
-- END ALGORITHM CATALOG MENU
