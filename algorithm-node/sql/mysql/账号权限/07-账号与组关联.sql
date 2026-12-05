-- accounts_nodeuser_groups · 本地账号所属的权限组
CREATE TABLE `accounts_nodeuser_groups` (
  `id` bigint NOT NULL AUTO_INCREMENT,
  `nodeuser_id` bigint NOT NULL,
  `group_id` int NOT NULL,
  PRIMARY KEY (`id`),
  UNIQUE KEY `accounts_nodeuser_groups_nodeuser_id_group_id_d0f16965_uniq` (`nodeuser_id`,`group_id`),
  KEY `accounts_nodeuser_groups_group_id_1809052f_fk_auth_group_id` (`group_id`),
  CONSTRAINT `accounts_nodeuser_gr_nodeuser_id_bd503ee0_fk_accounts_` FOREIGN KEY (`nodeuser_id`) REFERENCES `accounts_nodeuser` (`id`),
  CONSTRAINT `accounts_nodeuser_groups_group_id_1809052f_fk_auth_group_id` FOREIGN KEY (`group_id`) REFERENCES `auth_group` (`id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
