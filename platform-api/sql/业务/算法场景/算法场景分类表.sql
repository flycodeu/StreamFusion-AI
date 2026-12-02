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
  AND NOT EXISTS (SELECT 1 FROM information_schema.TABLE_CONSTRAINTS WHERE CONSTRAINT_SCHEMA=DATABASE()
      AND TABLE_NAME='algo_scenario' AND CONSTRAINT_NAME='fk_algo_scenario_category');
