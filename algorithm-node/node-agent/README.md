# Node Agent

Python 3.12、uv、MySQL 8。Linux 安装 mysqlclient 需要系统开发头文件，Ubuntu 可用 `sudo apt install pkg-config default-libmysqlclient-dev build-essential python3-dev`。Vue 3 控制台（源码位于 `../node-web`）已预编译并随 Agent 静态目录提供，运行期无需额外启动 Node 服务。

## 配置

首次复制 [.env.example](.env.example) 为 `.env`。填写 `SF_AGENT_MYSQL_HOST`、`SF_AGENT_MYSQL_PORT`、`SF_AGENT_MYSQL_DATABASE`、`SF_AGENT_MYSQL_USER`、`SF_AGENT_MYSQL_PASSWORD`。库需已存在。[建库 SQL](sql/00-create-database.sql) · [14 张 MySQL 表的用途说明](../sql/README.md)

| 访问 | 配置 |
|---|---|
| 日志时区 | `SF_AGENT_LOG_TIMEZONE=+08:00`（北京时间）。可填其他 UTC 偏移，如 `+00:00`，重启后生效 |
| 本机 HTTP | 默认 `127.0.0.1:8100` |
| 局域网 HTTP | `SF_AGENT_HOST` 设为服务器 IP 或 `0.0.0.0`。使用额外域名时，在 `SF_AGENT_ALLOWED_HOSTS` 填写域名，多个用逗号分隔 |
| HTTPS | 同时设置 `SF_AGENT_TLS_CERT` 和 `SF_AGENT_TLS_KEY`，重启 Agent |

## 节点接入与任务接收

1. 在平台「节点管理 → 算法节点」登记节点 ID、名称、协议、IP 与端口，系统会生成并展示一次性接入凭据（`SF_AGENT_PLATFORM_TOKEN`）。可点击「检测」核对节点连通性。
2. 在 Agent 的环境文件设置 `SF_AGENT_PLATFORM_URL`（支持 `http://` 或 `https://`）、`SF_AGENT_NODE_ID` 和 `SF_AGENT_PLATFORM_TOKEN`。Agent 自动读取 Runtime 声明的场景，`SF_AGENT_SCENARIOS` 可补充场景或指定参数修订。平台使用私有 CA 时，用 `SF_AGENT_PLATFORM_CA` 指向 PEM 证书。
3. 算法控制台打开「节点管理 → 平台接入」查看平台已接收的模型、场景、运行数、分配数和上报状态。上报被拒时可查看最近成功样本与接收时间，节点数据库恢复后自动重试初始化。页面下方可查看接入来源；打开「节点管理 → 任务记录」查看平台下发的任务版本、接收时间及脱敏快照。

## 启动

```powershell
uv run --locked python manage.py migrate
uv run --locked python manage.py createsuperuser --username admin
uv run --locked python -m app
```

前两条用于新库初始化；最后一条单进程同时启动 API 与内置 Vue 控制台，打开 [节点控制台](http://127.0.0.1:8100/node/)，局域网用服务器 IP 替换回环地址。若修改了 `algorithm-node/node-web` 前端代码，在仓库根目录执行 `pnpm --dir algorithm-node/node-web run build` 即可更新内置产物。账号 4–8 位，密码 8–12 位。需要重设密码时用 `uv run --locked python manage.py changepassword admin`。

## 选择环境

默认 `local` 使用 `.env` 和可选的 `.env.local`。在启动或管理命令末尾加 `--env dev|test|staging|prod`，即可加载对应的 `.env.<环境名>`。也可以用 `$env:SF_NODE_ENV = 'test'` 为当前终端选环境。进程环境变量优先于文件。

## 运行与排障

Agent 固定单 Web worker，在启动采样和平台注册前独占本机工作目录。收到“已有 Agent 在运行”时停止对应服务，保留 `node-agent.lock` 文件；持锁进程退出后内核自动解锁。更新程序版本应沿用同一工作目录。跨主机的节点身份冲突由平台的实例和租约校验处理。[Linux 后台启停](../deploy/systemd/README.md)

| 数据位置 | 用途与故障定位 |
|---|---|
| 节点 MySQL | 统一持久化账号、会话、管理审计、平台来源、活动任务收件箱、运行状态和长期任务历史。数据库故障时，先查服务日志和 `/health`，再从 Agent 目录执行 `uv run --locked python -m app.environment --env prod` 查看连接结果；版本升级先运行 `uv run --locked python manage.py migrate`。 |
| 工作目录的 `environment.json` | 最近一次控制台探测的脱敏结果，可重新生成。命令行探测只输出结果。 |
