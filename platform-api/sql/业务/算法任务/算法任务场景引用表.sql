CREATE TABLE algo_task_scenario_ref (
    task_id BIGINT NOT NULL,
    task_version BIGINT NOT NULL,
    binding_id VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    scenario_id BIGINT NOT NULL,
    PRIMARY KEY(task_id,task_version,binding_id),
    INDEX ix_algo_task_scene(scenario_id,task_id),
    CONSTRAINT fk_algo_ref_task FOREIGN KEY(task_id) REFERENCES algo_task(id),
    CONSTRAINT fk_algo_ref_scene FOREIGN KEY(scenario_id) REFERENCES algo_scenario(id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='草稿及发布版场景引用';
