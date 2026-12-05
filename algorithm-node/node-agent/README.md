# Node Agent

Python 3.12、uv、MySQL 8。Linux 安装 mysqlclient 需要系统开发头文件，Ubuntu 可用 `sudo apt install pkg-config default-libmysqlclient-dev build-essential python3-dev`。管理页面和字体随 Python 依赖提供。

## 配置

首次复制 [.env.example](.env.example) 为 `.env`。填写 `SF_AGENT_MYSQL_HOST`、`SF_AGENT_MYSQL_PORT`、`SF_AGENT_MYSQL_DATABASE`、`SF_AGENT_MYSQL_USER`、`SF_AGENT_MYSQL_PASSWORD`。库需已存在。[建库 SQL](sql/00-create-database.sql) · [11 张表的用途与初始化 SQL](../sql/README.md)

| 访问 | 配置 |
|---|---|
| 日志时区 | `SF_AGENT_LOG_TIMEZONE=+08:00`（北京时间）。可填其他 UTC 偏移，如 `+00:00`，重启后生效 |
| 本机 HTTP | 默认 `127.0.0.1:8100` |
| 局域网 HTTP | `SF_AGENT_HOST` 设为服务器 IP 或 `0.0.0.0`。使用额外域名时，在 `SF_AGENT_ALLOWED_HOSTS` 填写域名，多个用逗号分隔 |
| HTTPS | 同时设置 `SF_AGENT_TLS_CERT` 和 `SF_AGENT_TLS_KEY`，重启 Agent |

## 启动

```powershell
uv run --locked python manage.py migrate
uv run --locked python manage.py createsuperuser --username admin
uv run --locked python -m app
```

前两条用于新库初始化。打开 [节点控制台](http://127.0.0.1:8100/node/)，局域网用服务器 IP 替换回环地址。账号 4–8 位，密码 8–12 位。需要重设密码时用 `uv run --locked python manage.py changepassword admin`。

## 选择环境

默认 `local` 使用 `.env` 和可选的 `.env.local`。在启动或管理命令末尾加 `--env dev|test|staging|prod`，即可加载对应的 `.env.<环境名>`。也可以用 `$env:SF_NODE_ENV = 'test'` 为当前终端选环境。进程环境变量优先于文件。

## 运行与排障

Agent 固定单 Web worker，在启动采样和平台注册前独占本机工作目录。收到“已有 Agent 在运行”时停止对应服务，保留 `node-agent.lock` 文件；持锁进程退出后内核自动解锁。更新程序版本应沿用同一工作目录。跨主机的节点身份冲突由平台的实例和租约校验处理。[Linux 后台启停](../deploy/systemd/README.md)

| 数据位置 | 用途与故障定位 |
|---|---|
| 节点 MySQL | 账号、会话、管理审计。数据库故障时，先查服务日志和 `/health`，再从 Agent 目录执行 `uv run --locked python -m app.environment --env prod` 查看连接结果。 |
| 工作目录的 `task-inbox.sqlite3` | 已核验的平台任务快照，由 Agent 同步循环写入。写入失败时无法确认新快照已接收。 |
| 工作目录的 `environment.json` | 最近一次控制台探测的脱敏结果，可重新生成。命令行探测只输出结果。 |
