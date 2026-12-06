-- platform_source · 已接入的平台地址、节点身份与最近同步时间
CREATE TABLE `platform_source` (
  `source_key` varchar(64) NOT NULL,
  `node_id` varchar(128) NOT NULL,
  `address` varchar(512) NOT NULL,
  `first_connected_at` datetime(6) NOT NULL,
  `last_sync_at` datetime(6) NULL,
  PRIMARY KEY (`source_key`),
  KEY `idx_platform_source_conn` (`first_connected_at` DESC, `source_key`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
