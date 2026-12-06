-- task_history · 长期留存的平台任务分配快照与启停记录
CREATE TABLE `task_history` (
  `id` bigint NOT NULL AUTO_INCREMENT,
  `source` varchar(64) NOT NULL,
  `assignment_id` varchar(64) NOT NULL,
  `version` bigint NOT NULL,
  `task_id` varchar(64) NOT NULL,
  `epoch` bigint NOT NULL,
  `digest` varchar(64) NOT NULL,
  `spec` longtext NOT NULL,
  `received_at` datetime(6) NOT NULL,
  `state` varchar(32) NOT NULL,
  `stopped_at` datetime(6) NULL,
  PRIMARY KEY (`id`),
  UNIQUE KEY `uq_task_history_src_assign_ver` (`source`, `assignment_id`, `version`),
  KEY `idx_task_history_received` (`received_at` DESC, `source`, `assignment_id`, `version`),
  KEY `idx_task_history_task_id` (`task_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
