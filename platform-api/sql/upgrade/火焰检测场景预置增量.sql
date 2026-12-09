-- Optional, one-time introduction of the default fire detection scene in an existing catalog.
SET NAMES utf8mb4;
SET time_zone = '+08:00';
START TRANSACTION;

-- Use the catalog service's writer lock so concurrent administrative changes take precedence.
SET @fire_seed_writer = NULL;
SELECT id INTO @fire_seed_writer FROM sys_role WHERE code='SUPER_ADMIN' FOR UPDATE;
SET @fire_seed_result = (
    SELECT CASE
        WHEN @fire_seed_writer IS NULL THEN 'MISSING_SYSTEM_ROLE'
        WHEN EXISTS (SELECT 1 FROM algo_scenario WHERE scenario_code='fire_detect' AND catalog_slot=0) THEN 'KEPT_EXISTING'
        WHEN EXISTS (SELECT 1 FROM algo_scenario WHERE scenario_code='fire_detect')
          OR EXISTS (SELECT 1 FROM sys_operation_log WHERE target_type='ALGO_SCENARIO'
                     AND action='SCENARIO_DELETE' AND result='SUCCESS'
                     AND JSON_UNQUOTE(JSON_EXTRACT(changes,'$.code'))='fire_detect') THEN 'KEPT_DELETED'
        WHEN NOT EXISTS (SELECT 1 FROM algo_scenario_category WHERE code='ENVIRONMENT') THEN 'CATEGORY_MISSING'
        WHEN EXISTS (SELECT 1 FROM algo_scenario WHERE id=30001) THEN 'ID_IN_USE'
        ELSE 'ADDED'
    END
);
INSERT INTO algo_scenario (id, scenario_code, name, category, created_by, updated_by)
SELECT 30001, 'fire_detect', '火焰检测', code, 0, 0 FROM algo_scenario_category
WHERE code='ENVIRONMENT' AND @fire_seed_result='ADDED';
COMMIT;
SELECT @fire_seed_result AS fire_detect_preset;
