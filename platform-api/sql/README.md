# 数据库初始化

已安装算法场景目录的库，先备份并核对 algo_scenario 的字段。缺少 defaults_json 时执行[场景布控默认值增量](upgrade/场景布控默认值增量.sql)。旧场景沿用原约定默认值，既有任务及发布快照无需回填。

平台使用 MySQL 8.0.17+。新部署导入 [streamfusion-mysql.sql](streamfusion-mysql.sql)，一次创建 67 张表及必要的索引、约束和初始数据。

已安装识别结果表的开发库，停止平台及算法节点写入并备份后，执行一次[算法联通阶段升级](upgrade/算法联通阶段任务引用与连接升级.sql)，再启动本批平台、Agent 和 Runtime。脚本补齐发布码流引用、运行连接指纹和识别输出字段，并撤销升级前的分配。任务重新同步后会建立新运行。历史结果保留。

新库在「环境监测」分类预置「火焰检测」（`fire_detect`）。已有场景目录的库可在备份后按需执行一次[火焰检测场景预置增量](upgrade/火焰检测场景预置增量.sql)。脚本返回 `ADDED` 表示已新增，`KEPT_EXISTING` 或 `KEPT_DELETED` 表示保留原配置或删除记录。若已清理历史删除审计且没有归档记录，请先确认是否需要重新提供火焰检测。分类缺失或预置 ID 已被其他场景占用时，可在场景管理选择实际分类并手动登记。

已有算法任务及节点档案的数据库，备份后执行[识别结果增量](upgrade/识别结果增量.sql)，再启动新版平台。脚本补齐结果字段和修订回执表，分批回填能确定的历史归属，新增「算法管理 → 识别结果」，普通角色通过菜单管理授权。保留旧任务抽屉的访问规则。节点标注图需要登记为平台可读存储，并按节点绑定实例与桶。[回传、配置及验证](../../contracts/README.md#recognition-results)

已有算法任务库升级节点管理时，在目标平台库备份后，依次执行[节点档案表](业务/节点管理/节点档案表.sql)、[节点能力表](业务/节点管理/节点能力表.sql)、[节点管理菜单增量](upgrade/节点管理菜单增量.sql)。若已安装旧版 `algo_node_profile`（含 `simulation_only` 字段），执行[节点管理档案优化增量](upgrade/节点管理档案优化增量.sql)。升级动态容量与调度控制时，执行[节点管理动态容量与调度增量](upgrade/节点管理动态容量与调度增量.sql)与[任务分配节点字符集增量](upgrade/任务分配节点字符集增量.sql)。已有节点能力表还需执行[节点能力上报状态增量](upgrade/节点能力上报状态增量.sql)，以保存拒绝状态及上一次成功报告。菜单脚本核对目录、PAGE 和超管关系，保留普通角色授权。

已安装上一版的 63 表库，在备份副本执行[平台水印增量](upgrade/平台水印增量.sql)，补齐水印策略、安全设置页面及超级管理员授权。重复执行保留已保存的水印策略，并补齐旧水印表的列注释。随后执行[在线用户与超管菜单一致增量](upgrade/在线用户与超管菜单一致增量.sql)，核对在线用户页面、超级角色授权及登录记录索引。

已有完整页面的库，在备份后执行[五域导航增量](upgrade/五域导航增量.sql)。此脚本移动现有页面、调整显示信息，保留角色授权、启用状态和历史菜单 ID。新建的基础设施目录继承原监控目录的启用与可见设置。使用同一连接执行，遇错停止；重复执行不会递增已就位菜单的版本。安全告警沿用超级管理员的操作记录入口，视频分组合并显示在相机管理中。

**初始化脚本包含 `DROP TABLE`，只可在专用空库执行。** 已有库请先备份数据和加密密钥，按实际结构制定并验证迁移方案。应用启动时只读校验数据库结构。

## 安装

从仓库根目录打开 MySQL 客户端：

```sh
mysql --host=127.0.0.1 --port=3306 --user=<数据库账号> --password --default-character-set=utf8mb4
```

```sql
CREATE DATABASE streamfusion CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_as_ci;
USE streamfusion;
SOURCE platform-api/sql/streamfusion-mysql.sql;
```

如果已创建专用空库，从 `USE` 开始。自定义库名时同步配置 [JDBC URL](../config/README.md)。初始化预置 `SUPER_ADMIN`、五个菜单目录、二十二条页面记录和示例部门。一级目录「算法管理」包含任务、场景和分类三个页面。首个管理员按[快速开始](../../README.md#快速开始)创建。

旧实验库的数据可以通过 [设备模型升级 SQL](upgrade/README.md) 转入新库，保留原库供回退。

算法菜单的维护源在[权限/菜单表.sql](业务/权限/菜单表.sql)，默认超级管理员 PAGE 授权在[角色菜单关联表.sql](业务/权限/角色菜单关联表.sql)。若任务业务表已安装且只需补菜单，在备份副本执行[算法管理菜单增量.sql](upgrade/算法管理菜单增量.sql)。该脚本先检查菜单 ID、路由和模块键冲突，随后在事务中补目录、页面和超级管理员授权。重复执行时保留普通角色授权、启用与可见设置。

### 已安装场景和分类的库

已安装 P0-01 的 55 表库先备份，在备份副本演练以下升级。生成器读取七份任务与节点逐表维护源。用 PowerShell 7.4 或更高版本生成 UTF-8 SQL，检查后通过 MySQL 客户端在目标库内执行。

```powershell
python scripts/export-task-upgrade.py > p0-task-upgrade.sql
```

```sql
SOURCE p0-task-upgrade.sql
SOURCE platform-api/sql/upgrade/相机单分组与算法任务兼容升级.sql
```

升级前会检查目录、原页面、占用的路由和新表名，再建立任务表，调整目录名称及排序，为超级管理员补上任务页面。普通角色的旧授权继续生效。启用任务管理需要授予任务页面、现有相机模块及设备范围。应用回退时可停用任务页面并保留新表，原有场景、分类和历史结果可继续保留。

### 从设备模型安装场景和任务

已使用 53 表设备模型的库，新增场景目录时先在备份副本演练。确认尚无场景目录及旧模型、插件、发布版表、`SUPER_ADMIN` 已启用。以下查询应返回零行。已有 PAGE 若使用同一模块键，其普通角色会继承目录操作权，须先处理冲突。

```sql
SELECT id, name, route_name, path, component_key, module_key
FROM sys_menu
WHERE id IN (1107,1200,1201,1202) OR (parent_id IS NULL AND name IN ('算法场景','算法管理'))
   OR route_name IN ('AlgorithmScenarios','AlgorithmCategories','AlgorithmTasks')
   OR path IN ('/algorithm/scenarios','/algorithm/categories','/algorithm/tasks')
   OR component_key IN ('/algorithm/Scenarios','/algorithm/Categories','/algorithm/Tasks')
   OR module_key IN ('algorithm_catalog','algorithm_category','algorithm_task');
```

选定目标库后，在仓库根目录启动的 MySQL 客户端按顺序执行以下逐表文件。菜单增量创建目录 1200 及子页面 1202、1107、1201，初始仅超级管理员获授三个页面，普通角色由管理员授权。

```sql
SOURCE platform-api/sql/业务/算法场景/算法场景分类表.sql
SOURCE platform-api/sql/业务/算法场景/算法场景表.sql
SOURCE platform-api/sql/业务/算法任务/算法任务表.sql
SOURCE platform-api/sql/业务/算法任务/算法任务场景引用表.sql
SOURCE platform-api/sql/业务/算法任务/算法任务版本表.sql
SOURCE platform-api/sql/业务/算法任务/算法任务分配表.sql
SOURCE platform-api/sql/业务/算法任务/算法任务操作表.sql
SOURCE platform-api/sql/业务/算法任务/算法节点表.sql
SOURCE platform-api/sql/业务/算法任务/算法任务结果表.sql
SOURCE platform-api/sql/upgrade/算法管理菜单增量.sql
SOURCE platform-api/sql/upgrade/相机单分组与算法任务兼容升级.sql
```

Windows 的 `mysql.exe` 若对中文路径提示 `Failed to open file`，可在 PowerShell 中读取文件内容再交给客户端。将 `$file` 依次设为上面各个路径，每份成功后再执行下一份。

```powershell
$OutputEncoding = [Text.UTF8Encoding]::new($false)
$file = 'platform-api/sql/业务/算法场景/算法场景分类表.sql'
Get-Content -LiteralPath $file -Raw -Encoding utf8 | mysql.exe --default-character-set=utf8mb4 --host=127.0.0.1 --port=3306 --user='<数据库账号>' --password --database='<目标库>'
if ($LASTEXITCODE -ne 0) { throw "执行失败：$file" }
```

MySQL DDL 会逐条提交。执行中断时，核对已建表和索引的定义，从首条未成功的语句继续。若末尾的菜单插入发生冲突，先回滚当前菜单事务并核对现有 ID 与路由。应用退回旧版时，停用新菜单，保留已登记的目录数据。

<a id="已安装场景管理的-57-表库"></a>

### 已安装场景管理的 57 或 58 表库

先备份数据库并暂停旧应用写入。在 SQL 客户端选中实际业务库，开“遇错停止”，**在同一连接执行完整的[场景目录按编码对接.sql](upgrade/场景目录按编码对接.sql)**。当前升级文件从菜单、分类外键到历史表归档一次完成，适用于原一级页面、视频目录子页及已安装独立分类页的布局。最后一个结果集 `scenario_catalog = READY` 后启动配套应用。无需执行新库初始化脚本。

- `algo_scenario` 原位保留全部记录及旧列 `description`、`release_draft`。新版只读写名称、业务编码、分类、启停和技术字段。
- `algo_model_version`、`algo_plugin_version`、`algo_scenario_release` 原子改名为同名的 `legacy_algo_*` 历史表。冻结记录、摘要、操作者和原外键随表保留。曾有发布记录的场景可停用，历史外键仍保护它免于硬删除。升级库保留这三张额外表，完成目录升级后继续执行上述 P0 任务增量。
- 普通角色原有菜单授权和启停状态保留。后加的分类管理权限仍由管理员单独授予。重放脚本不会重建归档表或覆盖自定义分类。旧发布配置中曾选用不同识别能力的场景，接入前应由算法方核对其业务编码是否支持。
- 若返回 `REVIEW_REQUIRED` 或检查约束错误，先按错误名核对目标库、旧表与归档名冲突、菜单占用或分类引用。脚本会在执行归档前检查这些条件。MySQL DDL 逐条提交，修正后可从头重跑。恢复旧版前保留升级后写入的数据，再恢复备份和对应应用版本。

若启动日志提示缺少 `algo_scenario.category -> algo_scenario_category.code`，新版脚本可在旧 CHECK 已移除时单独补建外键。遇到 `ck_scene_code_category` 时，在选定的库执行以下只读查询。返回的编码需要先在分类字典中核实归属；脚本保留原场景值，修正后可重跑。查询无缺失时再检查分类菜单冲突及 `SHOW CREATE TABLE algo_scenario` 的实际约束。

```sql
SELECT s.category, COUNT(*) AS affected_scenes
FROM algo_scenario AS s LEFT JOIN algo_scenario_category AS c ON c.code=s.category
WHERE c.id IS NULL GROUP BY s.category;
```

已有 61 表任务预览库可用 `python scripts/export-task-upgrade.py --from-task-preview` 生成专项增量。先停旧平台、备份并检查脚本，再在目标库执行。脚本同时校验菜单占用并补齐菜单名称、顺序和授权。历史分配标为归档，旧联调结果留在原表。没有历史分配时，节点实例列采用与新装库相同的非空约束。已发布任务保留草稿和版本，管理员选择已登记的节点或自动分配后重新发布。若中途失败，按已完成的 DDL 核对并续做，或恢复备份。完成节点任务表升级后继续执行下方的单分组增量。全新安装使用汇总 SQL。

## 维护

逐表定义按业务归属存放，文件名使用中文业务名称并以 `表.sql` 结尾。MySQL 表名沿用现有英文标识。

| 目录 | 包含内容 |
|---|---|
| [用户](业务/用户/) | 用户、部门、用户与部门的关系 |
| [权限](业务/权限/) | 角色、菜单、用户角色和角色菜单授权 |
| [安全审计](业务/安全审计/) | 登录记录、IP 封禁、操作审计、审计保留与导出 |
| [相机](业务/相机/) | 来源接入、设备、通道、码流、分组与账户授权、状态及巡检计划 |
| [视频预览](业务/视频预览/) | 预览节点、源归属、输出预占及远程观看 |
| [图床](业务/图床/) | 存储实例、范围、任务、清理与保留策略 |
| [巡检执行](业务/巡检执行/) | 控制、预算、作业、运行、结果、领取回执与证据 |
| [算法任务](业务/算法任务/) | 任务、场景引用、发布快照、分配、幂等操作、节点登记和检测结果 |
| [算法场景](业务/算法场景/) | 场景基础资料与分类 |
| [节点管理](业务/节点管理/) | 人工登记的节点档案和当前节点实例上报的能力摘要 |

新增表时，将逐表文件放入对应目录，在 [SQL 生成器](../../scripts/export-sql.ps1) 中按外键依赖登记。从仓库根目录执行以下命令生成并核对汇总。

```powershell
./scripts/export-sql.ps1
./scripts/export-sql.ps1 -Check
```

## 已安装节点任务表的数据库

停止本地平台写入并备份后，执行[相机单分组与算法任务兼容升级](./upgrade/相机单分组与算法任务兼容升级.sql)。此前版本按上文升级到节点任务表后也需执行此步。脚本首先列出归属多个组的设备并中止；由负责人确定直属分组后再执行。已分配设备只允许一个直属分组，待分配设备可以无组。设备、通道和历史任务 ID 保留。脚本可以重跑。区域历史从首次升级时刻起记录，之前的检测结果保留空归属。
