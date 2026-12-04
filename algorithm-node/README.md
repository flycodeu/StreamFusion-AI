# Algorithm Node

这是第三个顶层项目，包含两个独立 Python 3.12 环境和进程：

- `node-agent/` 提供节点健康接口（默认 8100）及可选的出站任务同步。
- `runtime/` 提供 Runtime 健康接口（默认 8101）。视频解码、推理和检测画面由后续 Runtime 工作包接入。

启用同步时在 Agent 环境配置 `SF_AGENT_PLATFORM_URL`（HTTPS 平台根地址）、`SF_AGENT_NODE_ID`、`SF_AGENT_PLATFORM_TOKEN`，以及 `SF_AGENT_SCENARIOS`（场景编码到参数修订的 JSON 对象）。服务端为相同节点 ID 配置匹配的凭据和场景参数约定。[环境变量](node-agent/.env.example) · [节点接口](../contracts/README.md)

Agent 登记实例、拉取分配并等待变更。它校验摘要，将配置保存到工作目录的 `task-inbox.sqlite3`，提交成功后上报接单。收到撤销时仅清理对应分配的版本。任务详情在收到执行方的 RUNNING 回执后显示运行。未配置平台连接时可独立使用健康入口。两个进程分别维护环境和依赖。

在各自目录运行 `uv sync --locked` 安装，再用以下命令启动：

```powershell
# node-agent 目录
uv run --locked python -m app
# runtime 目录（另一个终端）
uv run --locked python -m app
```

各目录执行 `uv run --locked python -m pytest` 可测试健康接口、配置校验、错误响应与日志脱敏。Ctrl+C 停止服务。

复制各目录的 `.env.example` 为 `.env.local` 后修改本地配置（不要覆盖已有文件）。
Agent 使用 SF_AGENT_*，Runtime 使用 SF_RUNTIME_*；启动时校验配置。
完整配置、日志、质量检查说明见 [开发指南](../DEVELOPMENT.md)。

对支持场景自定义参数的算法，在节点的场景能力映射中登记 `standard-2`。平台按编码和修订选择节点。每项扩展值位于 `scenarios[].params`，类型为数值、布尔或文本。未传可选参数时使用算法自身默认值。
