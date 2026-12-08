-- local_task · 节点本地创建的独立算法任务与加密视频源
CREATE TABLE `local_task` (
  `id` bigint NOT NULL AUTO_INCREMENT,
  `name` varchar(128) NOT NULL,
  `source_type` varchar(16) NOT NULL,
  `source_display` varchar(512) NOT NULL,
  `source_encrypted` longtext NOT NULL,
  `version` bigint NOT NULL,
  `desired_state` varchar(16) NOT NULL,
  `config_json` longtext NOT NULL,
  `created_at` datetime(6) NOT NULL,
  `updated_at` datetime(6) NOT NULL,
  PRIMARY KEY (`id`),
  KEY `local_task_desired_state` (`desired_state`),
  KEY `idx_local_task_updated` (`updated_at` DESC, `id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;