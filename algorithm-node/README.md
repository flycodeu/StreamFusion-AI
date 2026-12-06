# 算法节点

管理页面由 Django 提供，随 Agent 安装。节点使用独立的 MySQL 8 数据库。[数据库表清单与初始化 SQL](sql/README.md)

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

前两条用于首次安装。日常启动只需最后一条。需要运行算法进程时，在另一个终端进入 `runtime` 并执行 `uv run --locked python -m app`。[局域网、HTTPS 和环境选择](node-agent/README.md)

## 手动安装 Linux 后台服务

使用随项目提供的 [systemd 服务](deploy/systemd/README.md)。安装一次后，在服务器上执行：

```bash
sudo systemctl enable --now streamfusion-node@node-agent streamfusion-node@runtime
systemctl status streamfusion-node@node-agent streamfusion-node@runtime
sudo systemctl stop streamfusion-node@node-agent streamfusion-node@runtime
```

前台开发用 `Ctrl+C` 停止。一个节点工作目录只运行一个 Agent；视频流由 Runtime 的执行层扩展。
