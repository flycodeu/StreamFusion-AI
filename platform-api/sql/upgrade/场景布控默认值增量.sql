  -- 已安装算法场景目录的开发库；每个库执行一次。MySQL 8 的单条 ALTER 为原子 DDL。
  ALTER TABLE algo_scenario ADD COLUMN defaults_json TEXT NULL COMMENT '场景布控默认值；空值使用算法约定' AFTER category;
