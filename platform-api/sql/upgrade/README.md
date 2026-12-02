# Platform MySQL 升级到设备模型

此入口用于仍采用旧相机定位结构的 51 表数据库。生成器从旧 `streamfusion` 读取数据，创建 `streamfusion_p2` 并写入当前 55 张应用表。已有 Flyway 历史表会另行复制。已经使用 53 表设备模型的库按[场景目录增量步骤](../README.md#安装)升级。保留原库、升级前应用和对应密钥供回退。

## 本机执行

1. 停止写旧库的服务，导出旧库备份，保留相机密钥配置。演练时将备份恢复到隔离 MySQL。
2. 按下文生成与源库匹配的升级 SQL，再从仓库根目录用 MySQL 批处理执行。执行账号需要读源库和写新库的权限，目标库须尚未创建。

   ```powershell
   mysql.exe --no-defaults --host=127.0.0.1 --port=3306 --user=root --password --default-character-set=utf8mb4 --execute='SOURCE .run/p2-upgrade/streamfusion-upgrade.sql'
   ```

3. 核对退出码为 0，末行返回目标库和设备、通道、码流数量。启动新版应用时将 JDBC 库名切到 `streamfusion_p2`，继续使用能解开原凭据的密钥配置。回退前先确认如何保留切换后写入新库的数据。

手工登记且无设备的 RTSP 通道按独立设备建档，设备沿用通道 ID、类型为未知，来源沿用登记通道的来源。码流 ID 和默认流选择保留。多条旧通道授权按设备合并。侧栏新增「算法场景」目录，包含「场景管理」和「分类管理」两个子页面。五个分类已预置，场景目录初始为空。两个页面初始仅授予内置超级管理员。升级后核对原菜单与授权，再用普通账号确认仍按原权限访问。

生成和执行 SQL 时都会检查超级管理员、目录和两个页面的 ID、顶层目录名称及页面的路由、组件和模块键。可用[菜单冲突查询](../README.md#安装)定位已有菜单，核对其角色后处理冲突。已安装 57 或 58 表的库按[场景编码增量升级](../README.md#已安装场景管理的-57-表库)保留场景、旧登记及发布记录。

## 生成升级 SQL

升级文件绑定旧定位记录摘要和目标库名。旧库修改了码流定位、换了源库或需要另一目标库名时，用旧库及配对的私有 YAML 重新生成。若校验提示旧巡检计划或检查仍在进行，先在旧应用结束任务并等待观看租约清理。历史计划有多个目标属于同一设备时，先确认保留哪个代表通道。

```powershell
uv run --project camera-inspector --locked --with pyyaml==6.0.3 python scripts/prepare-platform-upgrade.py --config platform-api/config/application-local.yml --source streamfusion --target streamfusion_p2 --output .run/p2-upgrade/streamfusion-upgrade.sql
```

升级 SQL 包含转换后的加密定位和摘要，保存在本机 `.run`。生成时指定尚未存在的文件名。生成器只读源库，在现有巡检 Python 环境中运行，YAML 解析器只用于此命令。
