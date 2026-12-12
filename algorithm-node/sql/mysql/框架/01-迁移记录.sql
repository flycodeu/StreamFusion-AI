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
