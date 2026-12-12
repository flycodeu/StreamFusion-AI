-- node_event_video · 告警录像摘要、暂存上传和补报状态（依赖 node_event_record）
CREATE TABLE `node_event_video` (
  `event_id` varchar(36) NOT NULL,
  `evidence_id` varchar(36) NOT NULL UNIQUE,
  `manifest` json NOT NULL,
  `missing_reason` varchar(64) NOT NULL,
  `bucket` varchar(128) NOT NULL,
  `state` varchar(16) NOT NULL,
  `retry_count` smallint UNSIGNED NOT NULL,
  `next_retry_at` datetime(6) NULL,
  `last_error` varchar(64) NOT NULL,
  `created_at` datetime(6) NOT NULL,
  `acked_at` datetime(6) NULL,
  PRIMARY KEY (`event_id`),
  KEY `idx_evt_video_outbox` (`state`, `next_retry_at`),
  CONSTRAINT `node_event_video_event_id_6068551c_fk_node_event_record_event_id` FOREIGN KEY (`event_id`) REFERENCES `node_event_record` (`event_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
