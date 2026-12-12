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
  ('sessions', '0001_initial', UTC_TIMESTAMP(6)),
  ('tasks', '0001_initial', UTC_TIMESTAMP(6)),
  ('tasks', '0002_localtask', UTC_TIMESTAMP(6)),
  ('tasks', '0003_inferencepolicy', UTC_TIMESTAMP(6)),
  ('event_records', '0001_initial', UTC_TIMESTAMP(6)),
  ('event_records', '0002_result_revisions', UTC_TIMESTAMP(6)),
  ('event_records', '0003_nodeeventvideo', UTC_TIMESTAMP(6));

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
  (6, 'accounts', 'nodeuser'),
  (7, 'tasks', 'platformsource'),
  (8, 'tasks', 'taskconfig'),
  (9, 'tasks', 'taskrun'),
  (10, 'tasks', 'taskhistoryrecord'),
  (11, 'event_records', 'nodeeventrecord'),
  (12, 'event_records', 'nodeeventimage'),
  (13, 'tasks', 'localtask'),
  (14, 'event_records', 'resultrunorigin'),
  (15, 'tasks', 'inferencepolicy'),
  (16, 'event_records', 'nodeeventvideo');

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
  (24, 6, 'view_nodeuser', 'Can view 节点账号'),
  (25, 7, 'add_platformsource', 'Can add 平台来源'),
  (26, 7, 'change_platformsource', 'Can change 平台来源'),
  (27, 7, 'delete_platformsource', 'Can delete 平台来源'),
  (28, 7, 'view_platformsource', 'Can view 平台来源'),
  (29, 8, 'add_taskconfig', 'Can add 任务收件箱'),
  (30, 8, 'change_taskconfig', 'Can change 任务收件箱'),
  (31, 8, 'delete_taskconfig', 'Can delete 任务收件箱'),
  (32, 8, 'view_taskconfig', 'Can view 任务收件箱'),
  (33, 9, 'add_taskrun', 'Can add 任务运行状态'),
  (34, 9, 'change_taskrun', 'Can change 任务运行状态'),
  (35, 9, 'delete_taskrun', 'Can delete 任务运行状态'),
  (36, 9, 'view_taskrun', 'Can view 任务运行状态'),
  (37, 10, 'add_taskhistoryrecord', 'Can add 平台任务执行记录'),
  (38, 10, 'change_taskhistoryrecord', 'Can change 平台任务执行记录'),
  (39, 10, 'delete_taskhistoryrecord', 'Can delete 平台任务执行记录'),
  (40, 10, 'view_taskhistoryrecord', 'Can view 平台任务执行记录'),
  (41, 11, 'add_nodeeventrecord', 'Can add 节点事件记录'),
  (42, 11, 'change_nodeeventrecord', 'Can change 节点事件记录'),
  (43, 11, 'delete_nodeeventrecord', 'Can delete 节点事件记录'),
  (44, 11, 'view_nodeeventrecord', 'Can view 节点事件记录'),
  (45, 12, 'add_nodeeventimage', 'Can add 节点事件图片'),
  (46, 12, 'change_nodeeventimage', 'Can change 节点事件图片'),
  (47, 12, 'delete_nodeeventimage', 'Can delete 节点事件图片'),
  (48, 12, 'view_nodeeventimage', 'Can view 节点事件图片'),
  (49, 13, 'add_localtask', 'Can add 本地任务'),
  (50, 13, 'change_localtask', 'Can change 本地任务'),
  (51, 13, 'delete_localtask', 'Can delete 本地任务'),
  (52, 13, 'view_localtask', 'Can view 本地任务'),
  (53, 14, 'add_resultrunorigin', 'Can add result run origin'),
  (54, 14, 'change_resultrunorigin', 'Can change result run origin'),
  (55, 14, 'delete_resultrunorigin', 'Can delete result run origin'),
  (56, 14, 'view_resultrunorigin', 'Can view result run origin'),
  (57, 15, 'add_inferencepolicy', 'Can add 推理配置'),
  (58, 15, 'change_inferencepolicy', 'Can change 推理配置'),
  (59, 15, 'delete_inferencepolicy', 'Can delete 推理配置'),
  (60, 15, 'view_inferencepolicy', 'Can view 推理配置'),
  (61, 16, 'add_nodeeventvideo', 'Can add 节点事件录像'),
  (62, 16, 'change_nodeeventvideo', 'Can change 节点事件录像'),
  (63, 16, 'delete_nodeeventvideo', 'Can delete 节点事件录像'),
  (64, 16, 'view_nodeeventvideo', 'Can view 节点事件录像');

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

-- task_run · 本地 worker 运行态、租约与平台回执状态表
CREATE TABLE `task_run` (
  `id` bigint NOT NULL AUTO_INCREMENT,
  `assignment_id` varchar(64) NOT NULL,
  `version` bigint NOT NULL,
  `task_id` varchar(64) NOT NULL,
  `epoch` bigint NOT NULL,
  `sha256` varchar(64) NOT NULL,
  `instance` varchar(64) NOT NULL,
  `run_id` varchar(128) NOT NULL,
  `actual_state` varchar(32) NOT NULL,
  `phase` varchar(32) NOT NULL,
  `worker_pid` int NULL,
  `lease_until` varchar(64) NULL,
  `last_renewed_at` double NOT NULL,
  `reason_code` varchar(64) NULL,
  `message` varchar(512) NULL,
  `reported_running` tinyint(1) NOT NULL,
  `reported_terminal` tinyint(1) NOT NULL,
  `updated_at` datetime(6) NOT NULL,
  PRIMARY KEY (`id`),
  UNIQUE KEY `uq_task_run_assign_ver` (`assignment_id`, `version`),
  KEY `task_run_instance_094032ca` (`instance`),
  KEY `task_run_run_id_c0da0baf` (`run_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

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

-- node_event_record · 节点事件持久化台账与平台幂等发件箱
CREATE TABLE `node_event_record` (
  `event_id` varchar(36) NOT NULL,
  `source_type` varchar(16) NOT NULL,
  `assignment_id` varchar(64) NOT NULL,
  `task_version` bigint NOT NULL,
  `run_id` varchar(128) NOT NULL,
  `origin_key` varchar(64) NOT NULL,
  `result_protocol` smallint unsigned NOT NULL,
  `result_revision` smallint unsigned NOT NULL,
  `result_metadata` json NOT NULL,
  `binding_id` varchar(64) NOT NULL,
  `scenario_code` varchar(64) NOT NULL,
  `subject_key` varchar(64) NOT NULL,
  `observed_at` datetime(6) NOT NULL,
  `model_digest` varchar(64) NOT NULL,
  `confidence` double NOT NULL,
  `reason_code` varchar(64) NOT NULL,
  `save_raw_image` tinyint(1) NOT NULL,
  `save_annotated_image` tinyint(1) NOT NULL,
  `evidence_ref` varchar(36) NULL,
  `frozen_payload` longtext NULL,
  `platform_state` varchar(24) NOT NULL,
  `retry_count` int NOT NULL,
  `next_retry_at` datetime(6) NULL,
  `last_error` varchar(512) NULL,
  `created_at` datetime(6) NOT NULL,
  `acked_at` datetime(6) NULL,
  PRIMARY KEY (`event_id`),
  KEY `node_event_record_run_id_d1f01b4f` (`run_id`),
  KEY `idx_evt_rec_destination` (origin_key, result_protocol, platform_state, next_retry_at),
  KEY `idx_evt_rec_outbox` (`platform_state`, `next_retry_at`),
  KEY `idx_evt_rec_assign` (`assignment_id`, `task_version`),
  KEY `idx_evt_rec_obs` (`observed_at` DESC)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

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

-- node_inference_policy · 节点推理限额、降限恢复名单与待确认版本
CREATE TABLE `node_inference_policy` (
  `id` smallint unsigned NOT NULL PRIMARY KEY,
  `version` bigint unsigned NOT NULL,
  `default_limit` smallint unsigned NOT NULL,
  `overrides` json NOT NULL,
  `protected` json NOT NULL,
  `pending` json NOT NULL,
  `updated_at` datetime(6) NOT NULL
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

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
