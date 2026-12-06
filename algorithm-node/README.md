# 算法节点

管理控制台基于 Vue 3 + Element Plus 构建并预编译内嵌于 Agent，启动 `node-agent` 即同时提供接口与管理页面（无需单独启动前端进程）。节点使用独立的 MySQL 8 数据库。[数据库表清单与初始化 SQL](sql/README.md)

## 整机初始化

在 `algorithm-node` 目录运行。Ubuntu/Debian 服务器由初始化脚本准备依赖，使用 systemd。Windows 本地先安装 uv。

| 环境 | 命令 | 后台运行方式 |
|---|---|---|
| Linux 服务器 | `sudo ./init.sh --env prod` | 独立的 systemd 服务，开机自启 |
| Windows 本地 | `.\init.ps1 -Env local` | 当前用户的计划任务，登录后自启 |

首次安装准备可访问的 MySQL 节点库。已有配置从所选环境文件读取。新环境会提示输入 MySQL 连接信息，并在库中还没有管理员时创建账号。初始化最后输出实测可访问的管理地址，例如 `http://192.168.1.20:8100/node/`。已有配置使用回环地址时，可在该环境的 Agent 文件中设置 `SF_AGENT_HOST=0.0.0.0`，并向局域网开放实际管理端口。

新装节点默认通过局域网提供 ZLM 预览（HTTP 8088、RTSP 8554）和 SeaweedFS 图片访问（S3 8333）。S3 密钥可在环境文件中指定，留空会自动生成并打印保存位置。

初始化优先复用已确认的 ZLM、SeaweedFS、Agent 和 Runtime。仅监听本机的媒体或存储端口会在日志中提示。不同程序占用所需端口时会报出冲突。FFmpeg 和 GStreamer 按任务调用。只查看服务发现结果，在已准备环境的机器上加 `--check` 或 `-Check`。[软件包、服务启停与故障定位](deploy/bootstrap/README.md)

## 分别启动开发进程

| 服务 | 本机地址 |
|---|---|
| Node Agent 管理界面 | [http://127.0.0.1:8100/node/](http://127.0.0.1:8100/node/) |
| Algorithm Runtime 健康检查 | [http://127.0.0.1:8101/health](http://127.0.0.1:8101/health) |

在 `node-agent` 将 [.env.example](node-agent/.env.example) 复制为 `.env`，填写 MySQL 配置。从该目录运行：

```powershell
uv run --locked python manage.py migrate
uv run --locked python manage.py createsuperuser --username admin
uv run --locked python -m app
```

前两条用于首次安装。日常启动只需最后一条，同时托管后端接口与 `/node/` 前端控制台；修改 `node-web` 源码后可执行 `pnpm --dir node-web run build` 重新生成内置静态资源。需要运行算法进程时，在另一个终端进入 `runtime` 并执行 `uv run --locked python -m app`。[局域网、HTTPS 和环境选择](node-agent/README.md)

## 手动安装 Linux 后台服务

使用随项目提供的 [systemd 服务](deploy/systemd/README.md)。安装一次后，在服务器上执行：

```bash
sudo systemctl enable --now streamfusion-node@node-agent streamfusion-node@runtime
systemctl status streamfusion-node@node-agent streamfusion-node@runtime
sudo systemctl stop streamfusion-node@node-agent streamfusion-node@runtime
```

前台开发用 `Ctrl+C` 停止。一个节点工作目录只运行一个 Agent；视频流由 Runtime 的执行层扩展。

## 运行日志

登录控制台，打开「系统管理 → 运行日志」，选择服务和日期。选中文件后可按级别、消息或 traceId 筛选，展开异常堆栈，或点「下载完整文件」导出该分卷。升级前的文件在「旧版日志」中查看。

每个服务按自己的日志时区归档，默认北京时间。例如 `node-agent/.run/logs/2026/12/06/node-agent.log` 和 `runtime/.run/logs/2026/12/06/algorithm-runtime.log`。Linux 托管安装默认写入 `/var/lib/streamfusion/{node-agent,runtime}/logs/`。默认保留 7 天，每天每服务最多保留 6 个分卷，每卷约 10 MiB。可在对应环境文件调整 `LOG_RETENTION_DAYS`、`LOG_BACKUPS`、`LOG_MAX_BYTES`，变量前缀分别为 `SF_AGENT_` 和 `SF_RUNTIME_`。手动更换 Runtime 工作目录时，将 Agent 的 `SF_AGENT_RUNTIME_LOG_DIR` 指向该目录下的 `logs`。
