-- accounts_nodeuser_user_permissions · 直接授予账号的权限项
CREATE TABLE `accounts_nodeuser_user_permissions` (
  `id` bigint NOT NULL AUTO_INCREMENT,
  `nodeuser_id` bigint NOT NULL,
  `permission_id` int NOT NULL,
  PRIMARY KEY (`id`),
  UNIQUE KEY `accounts_nodeuser_user_p_nodeuser_id_permission_i_d26fb850_uniq` (`nodeuser_id`,`permission_id`),
  KEY `accounts_nodeuser_us_permission_id_bbd714ef_fk_auth_perm` (`permission_id`),
  CONSTRAINT `accounts_nodeuser_us_nodeuser_id_905dc67f_fk_accounts_` FOREIGN KEY (`nodeuser_id`) REFERENCES `accounts_nodeuser` (`id`),
  CONSTRAINT `accounts_nodeuser_us_permission_id_bbd714ef_fk_auth_perm` FOREIGN KEY (`permission_id`) REFERENCES `auth_permission` (`id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
