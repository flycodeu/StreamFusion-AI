# Algorithm Runtime

在本目录使用 Python 3.12 和 uv 启动：

```powershell
uv run --locked python -m app
```

新建本地任务优先选择火焰检测（`fire_detect`）。将支持该场景的模型和清单安装到 Runtime 的模型目录后，节点会自动发现并匹配模型。烟雾检测（`smoke_detect`）、烟火检测（`fire_smoke`）和未戴安全帽（`helmet_missing`）可按已安装模型选择。

健康地址为 [http://127.0.0.1:8101/health](http://127.0.0.1:8101/health)。管理页面由 [Node Agent](../node-agent/README.md) 提供。

前台用 `Ctrl+C` 停止。Linux 后台使用 `streamfusion-node@runtime.service`，可独立启停。[systemd 安装和命令](../deploy/systemd/README.md)

按需从 [.env.example](.env.example) 复制配置。测试环境使用本目录的 `.env.test`，启动命令末尾加 `--env test`。修改 `SF_RUNTIME_PORT` 后，同步修改 Agent 的 `SF_AGENT_RUNTIME_PORT`。

日志默认使用北京时间。可在当前环境文件设置 `SF_RUNTIME_LOG_TIMEZONE=+08:00`，使用 UTC 时填 `+00:00`，重启后生效。

场景算法的输入、模型标签、判定与验证样例放在各自的 `app/scenes/plugins/<场景>/README.md`。
