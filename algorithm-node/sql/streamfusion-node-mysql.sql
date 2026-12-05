-- StreamFusion 算法节点 MySQL 8 空库初始化，按外键依赖顺序汇总。已有库使用 manage.py migrate。
SET NAMES utf8mb4;

-- django_migrations · Django 已应用的应用与迁移版本
CREATE TABLE `django_migrations` (
  `id` bigint NOT NULL AUTO_INCREMENT,
  `app` varchar(255) NOT NULL,
  `name` varchar(255) NOT NULL,
  `applied` datetime(6) NOT NULL,
  PRIMARY KEY (`id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

INSERT INTO django_migrations (app, name, applied) VALUES
  ('contenttypes', '0001_initial', UTC_TIMESTAMP(6)),
  ('contenttypes', '0002_remove_content_type_name', UTC_TIMESTAMP(6)),
  ('auth', '0001_initial', UTC_TIMESTAMP(6)),
  ('auth', '0002_alter_permission_name_max_length', UTC_TIMESTAMP(6)),
  ('auth', '0003_alter_user_email_max_length', UTC_TIMESTAMP(6)),
  ('auth', '0004_alter_user_username_opts', UTC_TIMESTAMP(6)),
  ('auth', '0005_alter_user_last_login_null', UTC_TIMESTAMP(6)),
  ('auth', '0006_require_contenttypes_0002', UTC_TIMESTAMP(6)),
  ('auth', '0007_alter_validators_add_error_messages', UTC_TIMESTAMP(6)),
  ('auth', '0008_alter_user_username_max_length', UTC_TIMESTAMP(6)),
  ('auth', '0009_alter_user_last_name_max_length', UTC_TIMESTAMP(6)),
  ('auth', '0010_alter_group_name_max_length', UTC_TIMESTAMP(6)),
  ('auth', '0011_update_proxy_permissions', UTC_TIMESTAMP(6)),
  ('auth', '0012_alter_user_first_name_max_length', UTC_TIMESTAMP(6)),
  ('accounts', '0001_initial', UTC_TIMESTAMP(6)),
  ('admin', '0001_initial', UTC_TIMESTAMP(6)),
  ('admin', '0002_logentry_remove_auto_add', UTC_TIMESTAMP(6)),
  ('admin', '0003_logentry_add_action_flag_choices', UTC_TIMESTAMP(6)),
  ('sessions', '0001_initial', UTC_TIMESTAMP(6));

-- django_content_type · 模型所属应用和模型名，供权限和审计引用
CREATE TABLE `django_content_type` (
  `id` int NOT NULL AUTO_INCREMENT,
  `app_label` varchar(100) NOT NULL,
  `model` varchar(100) NOT NULL,
  PRIMARY KEY (`id`),
  UNIQUE KEY `django_content_type_app_label_model_76bd3d3b_uniq` (`app_label`,`model`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

INSERT INTO django_content_type (id, app_label, model) VALUES
  (1, 'admin', 'logentry'),
  (2, 'auth', 'permission'),
  (3, 'auth', 'group'),
  (4, 'contenttypes', 'contenttype'),
  (5, 'sessions', 'session'),
  (6, 'accounts', 'nodeuser');

-- auth_permission · 各类模型的权限编码和名称
CREATE TABLE `auth_permission` (
  `id` int NOT NULL AUTO_INCREMENT,
  `name` varchar(255) NOT NULL,
  `content_type_id` int NOT NULL,
  `codename` varchar(100) NOT NULL,
  PRIMARY KEY (`id`),
  UNIQUE KEY `auth_permission_content_type_id_codename_01ab375a_uniq` (`content_type_id`,`codename`),
  CONSTRAINT `auth_permission_content_type_id_2f476e4b_fk_django_co` FOREIGN KEY (`content_type_id`) REFERENCES `django_content_type` (`id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

INSERT INTO auth_permission (id, content_type_id, codename, name) VALUES
  (1, 1, 'add_logentry', 'Can add log entry'),
  (2, 1, 'change_logentry', 'Can change log entry'),
  (3, 1, 'delete_logentry', 'Can delete log entry'),
  (4, 1, 'view_logentry', 'Can view log entry'),
  (5, 2, 'add_permission', 'Can add permission'),
  (6, 2, 'change_permission', 'Can change permission'),
  (7, 2, 'delete_permission', 'Can delete permission'),
  (8, 2, 'view_permission', 'Can view permission'),
  (9, 3, 'add_group', 'Can add group'),
  (10, 3, 'change_group', 'Can change group'),
  (11, 3, 'delete_group', 'Can delete group'),
  (12, 3, 'view_group', 'Can view group'),
  (13, 4, 'add_contenttype', 'Can add content type'),
  (14, 4, 'change_contenttype', 'Can change content type'),
  (15, 4, 'delete_contenttype', 'Can delete content type'),
  (16, 4, 'view_contenttype', 'Can view content type'),
  (17, 5, 'add_session', 'Can add session'),
  (18, 5, 'change_session', 'Can change session'),
  (19, 5, 'delete_session', 'Can delete session'),
  (20, 5, 'view_session', 'Can view session'),
  (21, 6, 'add_nodeuser', 'Can add 节点账号'),
  (22, 6, 'change_nodeuser', 'Can change 节点账号'),
  (23, 6, 'delete_nodeuser', 'Can delete 节点账号'),
  (24, 6, 'view_nodeuser', 'Can view 节点账号');

-- auth_group · Django 权限组名称
CREATE TABLE `auth_group` (
  `id` int NOT NULL AUTO_INCREMENT,
  `name` varchar(150) NOT NULL,
  PRIMARY KEY (`id`),
  UNIQUE KEY `name` (`name`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

-- accounts_nodeuser · 本地账号、密码哈希、登录锁定和当前会话标识
CREATE TABLE `accounts_nodeuser` (
  `id` bigint NOT NULL AUTO_INCREMENT,
  `password` varchar(128) NOT NULL,
  `last_login` datetime(6) DEFAULT NULL,
  `first_name` varchar(150) NOT NULL,
  `last_name` varchar(150) NOT NULL,
  `email` varchar(254) NOT NULL,
  `is_active` tinyint(1) NOT NULL,
  `date_joined` datetime(6) NOT NULL,
  `username` varchar(8) NOT NULL,
  `is_staff` tinyint(1) NOT NULL,
  `is_superuser` tinyint(1) NOT NULL,
  `failed_count` smallint unsigned NOT NULL,
  `locked_until` datetime(6) DEFAULT NULL,
  `session_key` varchar(40) NOT NULL,
  PRIMARY KEY (`id`),
  UNIQUE KEY `username` (`username`),
  CONSTRAINT `accounts_nodeuser_chk_1` CHECK ((`failed_count` >= 0))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

-- auth_group_permissions · 权限组授予的权限项
CREATE TABLE `auth_group_permissions` (
  `id` bigint NOT NULL AUTO_INCREMENT,
  `group_id` int NOT NULL,
  `permission_id` int NOT NULL,
  PRIMARY KEY (`id`),
  UNIQUE KEY `auth_group_permissions_group_id_permission_id_0cd325b0_uniq` (`group_id`,`permission_id`),
  KEY `auth_group_permissio_permission_id_84c5c92e_fk_auth_perm` (`permission_id`),
  CONSTRAINT `auth_group_permissio_permission_id_84c5c92e_fk_auth_perm` FOREIGN KEY (`permission_id`) REFERENCES `auth_permission` (`id`),
  CONSTRAINT `auth_group_permissions_group_id_b120cbf9_fk_auth_group_id` FOREIGN KEY (`group_id`) REFERENCES `auth_group` (`id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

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

-- django_session · Django 会话数据与过期时间
CREATE TABLE `django_session` (
  `session_key` varchar(40) NOT NULL,
  `session_data` longtext NOT NULL,
  `expire_date` datetime(6) NOT NULL,
  PRIMARY KEY (`session_key`),
  KEY `django_session_expire_date_a5c62663` (`expire_date`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

-- django_admin_log · 操作者、对象和操作摘要
CREATE TABLE `django_admin_log` (
  `id` int NOT NULL AUTO_INCREMENT,
  `action_time` datetime(6) NOT NULL,
  `object_id` longtext,
  `object_repr` varchar(200) NOT NULL,
  `action_flag` smallint unsigned NOT NULL,
  `change_message` longtext NOT NULL,
  `content_type_id` int DEFAULT NULL,
  `user_id` bigint NOT NULL,
  PRIMARY KEY (`id`),
  KEY `django_admin_log_content_type_id_c4bce8eb_fk_django_co` (`content_type_id`),
  KEY `django_admin_log_user_id_c564eba6_fk_accounts_nodeuser_id` (`user_id`),
  CONSTRAINT `django_admin_log_content_type_id_c4bce8eb_fk_django_co` FOREIGN KEY (`content_type_id`) REFERENCES `django_content_type` (`id`),
  CONSTRAINT `django_admin_log_user_id_c564eba6_fk_accounts_nodeuser_id` FOREIGN KEY (`user_id`) REFERENCES `accounts_nodeuser` (`id`),
  CONSTRAINT `django_admin_log_chk_1` CHECK ((`action_flag` >= 0))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
