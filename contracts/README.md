# 公共协议与 API 约定

场景目录已经实现。任务下发、算法接单和真实推理按 P0-02、P0-03、P1/P2 实施。公共报文使用独立的 Draft 2020-12 Schema 和可离线验证的合成样例。

| 消息 | 使用方式 |
|---|---|
| [TaskSpec 2.0](schemas/task-spec-v2.schema.json) · [下发样例](examples/task-spec-v2.example.json) | 新任务以 `taskScenarioId` 区分绑定，`scenarioCode` 标识双方约定的业务能力。相机、授权码流引用及任务配置在任务内；算法服务解析执行实现。 |
| [任务接单 1.0](schemas/task-admission.schema.json) · [接受](examples/task-admission.example.json) · [拒绝](examples/task-admission-rejected.example.json) | 整份任务检查通过后答复 ACCEPTED。拒绝时返回具体绑定、原编码和原因。回执按任务版本和分配身份匹配，首次有效观察另报实际运行。 |
| [Runtime Event 1.0](schemas/runtime-event.schema.json) | 事件保留原编码、taskScenarioId、taskId、runId、代次和修订，支持同一场景在不同点位独立布控。 |
| [Agent Sync 请求](schemas/agent-sync-request.schema.json) · [响应](schemas/agent-sync-response.schema.json) | 已有 1.0 同步信封继续承载节点能力和分配清单。通过登记协商可解的 TaskSpec 版本，明确支持 2.0 的节点才可以接收按编码发布的新任务。 |
| [历史 TaskSpec 1.0](schemas/task-spec.schema.json) · [原样例](examples/task-spec.example.json) | 按原字段解释历史分配。1.0 的模型、插件和场景发布号不用于推导新任务，不向仅支持 1.0 的节点下发 2.0。 |

同一分配的任务版本与原回执可重放。若同一键对应的任务内容发生冲突，拒绝覆盖。已停用场景禁止新布控；运行中的任务使用发布时的配置快照，迟到事件按原任务绑定入账。若目标节点尚未接入或能力过期，平台显示待确认。若算法服务明确拒绝，则展示其返回的 `UNSUPPORTED_SCENARIO_CODE`（没有此编码）、`SCENARIO_NOT_READY`（已知但当前无法执行）或 `UNSUPPORTED_SCENARIO_PARAMS`。预检和运行的时间点不同，接单回执不代替首帧。协议例中的 `params` 只传双方约定的任务参数。

在仓库根目录执行离线验证：

```powershell
uv run --project algorithm-node/node-agent --locked python -m pytest contracts/tests -q
```

## HTTP 基础约定

Platform 管理端使用 `/auth`、`/user`、`/roles`、`/menus`、`/departments`、`/audit` 等后端根路径，普通业务 JSON 成功与失败统一使用 `R<T>`。开发浏览器由前端传输层添加 `/api`，Vite 代理转发时去掉该前缀；它不是后端 API 版本前缀。

```json
{
  "code": "SUCCESS",
  "msg": "操作成功",
  "data": null,
  "traceId": "0123456789abcdef0123456789abcdef",
  "timestamp": "2026-09-16T00:00:00Z"
}
```

成功业务数据放data；无数据也保留null。错误保留真实4xx/5xx，使用字符串错误码与安全msg，不能HTTP200包装失败。创建使用201并保留Location，其他普通业务成功使用200。认证、用户、角色、菜单、部门、审计查询、登录记录、IP防护及监控接口已实现，字段以当前Controller、DTO/VO和运行版本OpenAPI为准。

登录先获取CSRF和一次性挑战，再向 `POST /auth/login/secure` 提交密文；没有公开明文登录入口。业务写请求带CSRF，通常通过body.version校验并发；删除及用户强制登出使用 `If-Match`。ID和version均为十进制字符串。

业务异常通过 `throw BusinessException.error(ErrorCode.CONFLICT)` 交统一异常处理；Security/CSRF和Servlet错误分派采用相同外壳，CSRF拒绝为403/CSRF_INVALID。业务响应设置no-store，响应头X-Trace-Id与正文一致。

Actuator健康与OpenAPI成功响应保持原样。非业务底座错误及Python接口仍使用以下既有结构；TaskSpec/Event/Agent Sync不改为R。

```json
{
  "code": "NOT_FOUND",
  "message": "Request rejected",
  "data": null,
  "traceId": "0123456789abcdef0123456789abcdef",
  "timestamp": "2026-09-16T00:00:00Z"
}
```

错误保持真实 HTTP 状态，不用 HTTP 200 表达失败。
客户端依赖 code 和 HTTP status，不解析 message/msg 文本；两类消息字段均不暴露原始输入、堆栈和内部异常。
响应头 X-Trace-Id 与错误体一致。UTC 时间使用带 Z 的 ISO 8601 / RFC 3339，保留可变小数精度。

| HTTP | code | 说明 |
|---|---|---|
| 400 / 422 | VALIDATION_ERROR | Java 请求绑定常用 400，FastAPI 参数验证为 422 |
| 404 | NOT_FOUND | 路由不存在 |
| 405 | METHOD_NOT_ALLOWED | 方法不支持，保留 Allow 头 |
| 500 | INTERNAL_ERROR | 未处理异常 |

Java 管理端已使用 401 UNAUTHORIZED、403 FORBIDDEN、409 CONFLICT、415 UNSUPPORTED_MEDIA_TYPE、
429 RATE_LIMITED 等状态映射。单账号单会话还使用401 SESSION_REPLACED和SESSION_FORCED_LOGOUT，前端根据错误码显示安全的会话结束摘要；不解析msg来决定逻辑。
Python 非 404/405 的显式 HTTPException 当前返回 HTTP_ERROR，
后续新增这些业务错误时需要同步映射与测试。
容器或代理在应用之前拒绝的请求不保证返回这个错误外壳。

管理分页的page从1开始、size默认20/最大100，使用公共PageQueryDto和PageResultVo；响应data包含items/page/size/total。引入游标分页时另行定义。

## 在线接口描述

- Java：`/v3/api-docs`提供OpenAPI JSON，prod默认关闭；管理端监控面板提供固定同源Swagger UI嵌入和JSON导出。
- Agent / Runtime：/openapi.json 与 /docs，DOCS_ENABLED=false 可关闭。
- 上述管理接口已实现；TaskSpec、Runtime Event、Agent Sync的Schema仍不是已经上线的任务/视频业务路由。
