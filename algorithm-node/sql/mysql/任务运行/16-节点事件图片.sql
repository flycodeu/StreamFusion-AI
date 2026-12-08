-- node_event_image · 节点事件双图暂存与 SeaweedFS 核验记录（依赖 node_event_record）
CREATE TABLE `node_event_image` (
  `image_id` varchar(36) NOT NULL,
  `event_id` varchar(36) NOT NULL,
  `kind` varchar(24) NOT NULL,
  `staging_path` varchar(512) NOT NULL,
  `bucket` varchar(128) NOT NULL,
  `object_key` varchar(256) NOT NULL,
  `size_bytes` bigint NOT NULL,
  `sha256` varchar(64) NOT NULL,
  `storage_state` varchar(24) NOT NULL,
  `retry_count` int NOT NULL,
  `next_retry_at` datetime(6) NULL,
  `last_error` varchar(512) NULL,
  `created_at` datetime(6) NOT NULL,
  `verified_at` datetime(6) NULL,
  `reclaimed_at` datetime(6) NULL,
  PRIMARY KEY (`image_id`),
  UNIQUE KEY `uq_node_evt_img_kind` (`event_id`, `kind`),
  KEY `idx_evt_img_queue` (`storage_state`, `next_retry_at`),
  CONSTRAINT `node_event_image_event_id_e72454ca_fk_node_event_record_event_id` FOREIGN KEY (`event_id`) REFERENCES `node_event_record` (`event_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
