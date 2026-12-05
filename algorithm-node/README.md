# 算法节点

准备 Python 3.12、uv 和可用的 MySQL 8 节点库。管理页面由 Django 提供，随 Agent 安装。[数据库表清单与初始化 SQL](sql/README.md)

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

## Linux 后台运行

使用随项目提供的 [systemd 服务](deploy/systemd/README.md)。安装一次后，在服务器上执行：

```bash
sudo systemctl enable --now streamfusion-node@node-agent streamfusion-node@runtime
systemctl status streamfusion-node@node-agent streamfusion-node@runtime
sudo systemctl stop streamfusion-node@node-agent streamfusion-node@runtime
```

前台开发用 `Ctrl+C` 停止。一个节点工作目录只运行一个 Agent；视频流由 Runtime 的执行层扩展。
