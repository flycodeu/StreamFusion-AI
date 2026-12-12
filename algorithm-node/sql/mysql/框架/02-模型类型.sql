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
