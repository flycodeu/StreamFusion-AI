# Platform MySQL 升级到设备模型

升级从旧 `streamfusion` 读取数据，创建 `streamfusion_p2` 并写入新版结构和转换后的数据。保留原库、升级前应用和对应密钥供回退。

## 本机执行

1. 停止写旧库的服务，导出旧库备份，保留相机密钥配置。演练时将备份恢复到隔离 MySQL。
2. 按下文生成与源库匹配的升级 SQL，再从仓库根目录用 MySQL 批处理执行。执行账号需要读源库和写新库的权限，目标库须尚未创建。

   ```powershell
   mysql.exe --no-defaults --host=127.0.0.1 --port=3306 --user=root --password --default-character-set=utf8mb4 --execute='SOURCE .run/p2-upgrade/streamfusion-upgrade.sql'
   ```

3. 核对退出码为 0，末行返回目标库和设备、通道、码流数量。启动新版应用时将 JDBC 库名切到 `streamfusion_p2`，继续使用能解开原凭据的密钥配置。回退前先确认如何保留切换后写入新库的数据。

隔离副本验证了 53 张应用表、保留的 Flyway 历史表、6 台设备、8 路通道、21 条定位及 2 个账号。手工登记且无设备的 RTSP 通道按独立设备建档，设备沿用通道 ID、类型为未知，来源沿用登记通道的来源。码流 ID 和默认流选择保留。多条旧通道授权按设备合并。

## 生成升级 SQL

升级文件绑定旧定位记录摘要和目标库名。旧库修改了码流定位、换了源库或需要另一目标库名时，用旧库及配对的私有 YAML 重新生成。若校验提示旧巡检计划或检查仍在进行，先在旧应用结束任务并等待观看租约清理。历史计划有多个目标属于同一设备时，先确认保留哪个代表通道。

```powershell
uv run --project camera-inspector --locked --with pyyaml==6.0.3 python scripts/prepare-platform-upgrade.py --config platform-api/config/application-local.yml --source streamfusion --target streamfusion_p2 --output .run/p2-upgrade/streamfusion-upgrade.sql
```

升级 SQL 包含转换后的加密定位和摘要，保存在本机 `.run`。生成时指定尚未存在的文件名。生成器只读源库，在现有巡检 Python 环境中运行，YAML 解析器只用于此命令。
