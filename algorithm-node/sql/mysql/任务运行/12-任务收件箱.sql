-- task_config · 当前活动任务分配快照与实例隔离收件箱
CREATE TABLE `task_config` (
  `id` bigint NOT NULL AUTO_INCREMENT,
  `assignment_id` varchar(64) NOT NULL,
  `version` bigint NOT NULL,
  `task_id` varchar(64) NOT NULL,
  `instance` varchar(64) NOT NULL,
  `digest` varchar(64) NOT NULL,
  `spec` longtext NOT NULL,
  `created_at` datetime(6) NOT NULL,
  `updated_at` datetime(6) NOT NULL,
  PRIMARY KEY (`id`),
  UNIQUE KEY `uq_task_config_assign_ver` (`assignment_id`, `version`),
  KEY `task_config_instance_50f96561` (`instance`),
  KEY `idx_task_config_task_id` (`task_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
