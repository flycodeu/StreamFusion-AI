CREATE TABLE algo_scenario (
    id BIGINT NOT NULL,
    scenario_code VARCHAR(128) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    name VARCHAR(64) NOT NULL,
    category VARCHAR(32) NOT NULL,
    catalog_slot BIGINT NOT NULL DEFAULT 0,
    defaults_json TEXT NULL COMMENT '场景布控默认值；空值使用算法约定',
    enabled BOOLEAN NOT NULL DEFAULT TRUE,
    version BIGINT NOT NULL DEFAULT 0,
    created_by BIGINT NOT NULL,
    updated_by BIGINT NOT NULL,
    created_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    updated_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    PRIMARY KEY (id),
    CONSTRAINT uq_algo_scenario_code UNIQUE (scenario_code,catalog_slot),
    CONSTRAINT fk_algo_scenario_category FOREIGN KEY (category) REFERENCES algo_scenario_category(code),
    CONSTRAINT ck_algo_scenario_version CHECK (version >= 0)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='算法场景目录';
CREATE INDEX ix_algo_scenario_updated ON algo_scenario(updated_at, id);

-- System preset for new installations. Parameter defaults are resolved by the scenario contract.
INSERT INTO algo_scenario (id, scenario_code, name, category, created_by, updated_by)
SELECT 30001, 'fire_detect', '火焰检测', code, 0, 0 FROM algo_scenario_category WHERE code='ENVIRONMENT';
