-- node_result_run_origin · 任务运行的原平台、协议与回执
CREATE TABLE `node_result_run_origin` (
  `run_id` varchar(128) NOT NULL PRIMARY KEY,
  `source_key` varchar(64) NOT NULL,
  `instance` varchar(64) NOT NULL,
  `assignment_id` varchar(64) NOT NULL,
  `task_version` bigint NOT NULL,
  `task_id` varchar(64) NOT NULL,
  `camera_id` varchar(64) NOT NULL,
  `epoch` bigint NOT NULL,
  `protocol` smallint unsigned NOT NULL,
  `running_confirmed` tinyint(1) NOT NULL,
  `created_at` datetime(6) NOT NULL
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
