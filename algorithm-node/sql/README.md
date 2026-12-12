# 算法节点 SQL

节点 MySQL 有 **20 张表**，保存账号、权限、会话、审计、迁移记录、平台来源、任务与运行历史、节点事件双图及告警录像台账和推理配置。

| 存储 | 表 | 用途 |
|---|---|---|
| MySQL | [accounts_nodeuser](mysql/账号权限/05-节点账号.sql) | 节点本机账号、密码哈希、启用状态、管理员标识、登录失败次数、锁定期限和当前会话标识。 |
| MySQL | [django_session](mysql/会话审计/09-登录会话.sql) | Django 登录会话及过期时间。账户表的 `session_key` 标识该账号当前有效的会话。 |
| MySQL | [django_admin_log](mysql/会话审计/10-管理审计.sql) | 控制台的登录、退出和账号管理操作，记录操作者、时间、对象及操作摘要。 |
| MySQL | [auth_group](mysql/账号权限/04-权限组.sql) | Django 原生权限组。当前节点控制台通过账号的管理员标识区分管理员与只读用户。 |
| MySQL | [auth_permission](mysql/账号权限/03-权限项.sql) | 每种模型对应的新增、修改、删除和查看权限。 |
| MySQL | [auth_group_permissions](mysql/账号权限/06-组与权限关联.sql) | 权限组与权限项的多对多关系。 |
| MySQL | [accounts_nodeuser_groups](mysql/账号权限/07-账号与组关联.sql) | 本机账号与权限组的多对多关系。 |
| MySQL | [accounts_nodeuser_user_permissions](mysql/账号权限/08-账号与权限关联.sql) | 直接授予本机账号的单项权限。 |
| MySQL | [django_content_type](mysql/框架/02-模型类型.sql) | 应用名和模型名的登记表，供权限项和管理审计引用。 |
| MySQL | [django_migrations](mysql/框架/01-迁移记录.sql) | 记录已经执行的 Django 迁移，升级时据此识别待执行项。 |
| MySQL | [platform_source](mysql/任务运行/11-平台来源.sql) | 按平台地址及节点身份保存首次接入和最近成功同步时间。 |
| MySQL | [task_config](mysql/任务运行/12-任务收件箱.sql) | 保存已接收的平台任务快照、SHA-256 摘要和 Agent 实例标识。分配 ID 与任务版本联合唯一，用于接单去重和回执重发。 |
| MySQL | [task_run](mysql/任务运行/13-任务运行状态.sql) | 保存本地 worker 运行标识、阶段、PID、租约截止时间、失败原因及平台回执进度。 |
| MySQL | [task_history](mysql/任务运行/14-平台任务执行记录.sql) | 以来源、分配及版本联合唯一，长期留存原始快照、摘要、接收时间和撤销时间，便于故障排查与审计追踪。 |
| MySQL | [node_event_record](mysql/任务运行/15-节点事件记录.sql) | 节点事件台账与平台幂等发件箱。`result_metadata` 保存 `resultKind` 和 `output`，`frozen_payload` 保存首次出站报文。 |
| MySQL | [node_event_image](mysql/任务运行/16-节点事件图片.sql) | 节点触发帧原图/标注图逐图索引、SHA-256、SeaweedFS 上传核验与暂存回收时间戳。 |
| MySQL | [node_event_video](mysql/任务运行/20-节点事件录像.sql) | 平台授权的告警录像摘要、实际覆盖时长、上传和补报状态。已有库执行 Django 迁移 `event_records.0003_nodeeventvideo`。 |
| MySQL | [local_task](mysql/任务运行/17-本地任务.sql) | 节点本地独立创建的任务名称、加密视频源、配置快照与期望启停状态。 |
| MySQL | [node_result_run_origin](mysql/任务运行/18-回传运行归属.sql) | 在启动平台 Worker 前冻结原平台来源、节点实例、配置版本、通道和协商的结果版本，持久记录 RUNNING 回执。 |
| MySQL | [node_inference_policy](mysql/任务运行/19-推理配置.sql) | 单行保存已生效的默认限额、按模型覆盖、降限恢复名单和待确认版本。已有节点按下方升级步骤应用 `tasks.0003_inferencepolicy`，首次配置前按每模型 5 路处理。 |

## 结果回传升级

已有节点库用 `uv run --locked python manage.py migrate --env prod` 增量升级。平台 v1 注册响应声明 `resultProtocolVersions` 包含 `2.0` 后，新运行按批次先发事件，图片核验后用原事件 ID 发修订 2。升级前待发事件按原 v1 正文重试，只绑定能从旧任务历史唯一核实的原平台；无法核实的记录标记 `ORIGINAL_PLATFORM_UNKNOWN`。补报超过 72 小时标记 `RESULT_REPLAY_EXPIRED`，保留事件与原有图片索引。节点改绑后旧平台的积压不会发送至新平台。

结构化结果直接写入 `event_records.0002_result_revisions` 已建立的 `node_event_record.result_metadata` JSON 列。`output.data` 保存场景的识别内容，首次出站时随 `OPEN` 一起冻结。节点库已应用该迁移即可使用本批结构化输出。本机开发库可在 `node-agent` 下执行 `uv run --locked python manage.py showmigrations --plan --env local` 核对，存在待执行项时使用 `manage.py migrate --env local`。Runtime 的结果由 Node Agent 接收并写入节点库。

## 初始化

日常安装和升级，从 `node-agent` 目录执行 `uv run --locked python manage.py migrate --env prod`。首次安装随后执行 `uv run --locked python manage.py createsuperuser --username admin --env prod`。

需要通过 SQL 交付**全新空库**时，从 `algorithm-node` 目录打开 MySQL 客户端执行以下命令。汇总脚本包含 20 张表、外键、索引及 Django 初始元数据，完成后直接创建管理员。已有库继续用 Django 迁移。[完整 MySQL SQL](streamfusion-node-mysql.sql)

```sql
SOURCE node-agent/sql/00-create-database.sql;
USE streamfusion_node;
SOURCE sql/streamfusion-node-mysql.sql;
```

## 更新副本

MySQL 结构以锁定的 Django 版本和项目迁移为准。变更迁移后，从新迁移的空库更新受影响的逐表 SQL 与框架初始记录，在本目录运行 `python build_mysql.py` 生成汇总，`python build_mysql.py --check` 可检查汇总是否同步。
