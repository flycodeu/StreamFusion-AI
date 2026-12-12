-- node_inference_policy · 节点推理限额、降限恢复名单与待确认版本
CREATE TABLE `node_inference_policy` (
  `id` smallint unsigned NOT NULL PRIMARY KEY,
  `version` bigint unsigned NOT NULL,
  `default_limit` smallint unsigned NOT NULL,
  `overrides` json NOT NULL,
  `protected` json NOT NULL,
  `pending` json NOT NULL,
  `updated_at` datetime(6) NOT NULL
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
