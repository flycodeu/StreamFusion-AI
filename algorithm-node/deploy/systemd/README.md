# Linux 服务

适用于使用 systemd 的 Linux。将 `algorithm-node` 放在 `/opt/streamfusion/algorithm-node`，准备非 root 系统账号及同名组 `streamfusion`。在 `node-agent`、`runtime` 两个目录分别执行 `uv sync --locked --no-dev`，填写各自的 `.env.prod`。服务账号需要能读取代码、配置并执行各自的 `.venv/bin/python` 及其指向的 Python 3.12。

服务将工作数据写入 `/var/lib/streamfusion/node-agent` 和 `/var/lib/streamfusion/runtime`。从前台部署切换时先停止原进程，使用原工作目录或离线迁移工作数据。新库在 `algorithm-node` 目录执行一次：

```bash
sudo install -d -m 0750 -o streamfusion -g streamfusion /var/lib/streamfusion/node-agent
sudo -u streamfusion env SF_AGENT_WORK_DIR=/var/lib/streamfusion/node-agent node-agent/.venv/bin/python node-agent/manage.py migrate --env prod
sudo -u streamfusion env SF_AGENT_WORK_DIR=/var/lib/streamfusion/node-agent node-agent/.venv/bin/python node-agent/manage.py createsuperuser --username admin --env prod
```

从同一目录安装服务：

```bash
sudo install -m 0644 deploy/systemd/streamfusion-node@.service /etc/systemd/system/
sudo systemctl daemon-reload
sudo systemctl enable --now streamfusion-node@node-agent streamfusion-node@runtime
```

| 操作 | 命令 |
|---|---|
| 状态 | `systemctl status streamfusion-node@node-agent streamfusion-node@runtime` |
| 查看 Agent 启动日志 | `journalctl -u streamfusion-node@node-agent -n 80 --no-pager` |
| 重启 Agent | `sudo systemctl restart streamfusion-node@node-agent` |
| 停止整个节点 | `sudo systemctl stop streamfusion-node@node-agent streamfusion-node@runtime` |
| 停止并取消开机启动 | `sudo systemctl disable --now streamfusion-node@node-agent streamfusion-node@runtime` |

两个服务可单独启停。异常退出后等待 5 秒重启，60 秒内最多启动 3 次。排除故障后执行 `sudo systemctl reset-failed streamfusion-node@node-agent` 再启动。正常停止由 systemd 发送 SIGTERM，最多等待 90 秒后清理该服务剩余进程。默认 HTTP 健康入口为 `127.0.0.1:8100/health` 和 `127.0.0.1:8101/health`。

服务默认使用 `prod`。需要其他环境、安装路径或原工作目录时，使用 `sudo systemctl edit streamfusion-node@node-agent` 设置实例覆盖。切换环境示例为在 `[Service]` 下写 `Environment=SF_NODE_ENV=test`，准备该组件的 `.env.test` 后重启。服务内设置的 `SF_AGENT_WORK_DIR` 和 `SF_RUNTIME_WORK_DIR` 优先于配置文件，目标目录须对服务账号可写。
