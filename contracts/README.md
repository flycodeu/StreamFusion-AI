# 公共协议与 API 约定

平台和算法节点通过以下协议下发任务、上报运行状态和识别结果。公共报文使用独立的 Draft 2020-12 Schema 和可离线验证的合成样例。

<a id="recognition-results"></a>

## 识别结果回传和看图

节点通过原注册回执中的 `data.resultProtocolVersions` 协商结果协议。新节点向 `POST /internal/algo/v2/events/batch` 发送 `2.0` 事件，同一 `eventId` 的第一份 `OPEN` 建立结果，第二份 `EVIDENCE_UPDATE` 关联同一标注图。最多 32 项、128 KiB。平台逐项回执，`ACCEPTED` 和 `DUPLICATE` 均表示修订已提交，`RETRY` 以原正文重试，`REJECTED`、`CONFLICT` 保留诊断。原节点重启并重新登记后，可以补报原运行窗口内的历史观察。v1 客户端继续使用单条接口。[结果协议](schemas/node-result-batch-v2.schema.json) · [两次修订样例](examples/node-result-batch-v2.example.json)

平台服务需能访问节点标注图所在的 S3 兼容存储。先在「图床存储」登记实际端点、只读凭据和允许的网络策略，再在平台配置中把节点 ID 绑定到该实例及节点实际使用的桶。以下 ID、桶名为示例。对象键为 `annotated/{evidenceId}.jpg`。首报即可入库，缺图时查看单项回执中的 `IMAGE_NOT_READABLE`，核对该映射、标注图是否已上传及服务端读权限。补报成功后，用户从平台事件入口查看图片。

批量请求使用 UTF-8 JSON，按实际字节数发送 `Content-Length`。节点提交前冻结正文并控制批大小。超限的批次收到 413 时拆分重发。

`OPEN` 可携带 `resultKind` 和 `output`。未指定类型时按 `ALARM` 处理。普通识别使用 `RECOGNITION`，必须提供 `output`。`output.schemaVersion` 由场景定义，`output.data` 为业务对象，例如 `{"mark":"000731","segments":["A07","002"],"values":[12,34]}`。字符串保留前导零，数组保留顺序。单份 `output` 最大 8 KiB，`data` 最深 8 层，每个对象或数组最多 64 项。首次提交即保存识别内容，`EVIDENCE_UPDATE` 只更新图片。部署带结构化输出的节点前，平台需支持同一份结果契约。

注册回执 `data.resultEvidenceRecovery=true` 表示平台支持补图恢复。修订 2 已确认 `MISSING` 且同一张图片随后上传校验成功时，节点可以发送 `EVIDENCE_UPDATE` 修订 3，状态为 `READY`。平台校验原节点、图片 ID 和已固定的对象位置，按事件 ID 与修订号幂等回执。修订 1 的识别内容和修订 2 的回执仍可追溯。

节点收到首报回执后最多等待 5 分钟再上报仍未完成的图片为 `MISSING`。平台首报接收 72 小时后仍无图片结论时，查询显示 `EXPIRED`，收到有效的后续证据后仍可显示 `READY`。

```yaml
platform:
  algorithm:
    result-media:
      nodes:
        edge-01:
          instance-id: 7001
          bucket: node-evidence
```

给值班用户授予「识别结果」页面和对应的相机数据范围。列表、总数、详情和图片分别复核当前权限。页面默认按上海业务日期查近七天。排障先用 `eventId` 定位唯一结果，按 `runId` 对照原分配，再按修订号核对节点发送状态和平台回执。Micrometer 指标 `algorithm.result.receipt` 记录各类回执的次数和耗时。`IMAGE_CHECK_DEFERRED` 表示本批慢存储探测已用完时间预算，该项按原文重试。Windows 可在平台目录执行下列跨端回归。先分别按各节点工程的锁文件安装 Agent 和 Runtime 环境。该测试启动隔离平台、对象存储 HTTP 夹具以及真实 Python 节点发送器。

```powershell
$env:SF_RESULT_AGENT_PYTHON = (Resolve-Path '../algorithm-node/node-agent/.venv/Scripts/python.exe').Path
.\mvnw.cmd '-Dtest=NodeResultPipelineTest,RecognitionResultsIntegrationTest' test
```

### 告警录像

平台只对已获点位授权、配置了前录或后录的 TaskSpec 2.2 平台任务签发 `scenarios[].evidence.recordingAuthorized=true`。缺省关闭。节点须通过 `alarmVideo=true` 声明具备编码与上传能力。普通识别、本地任务及历史未授权快照不生成录像。每次按帧达标后停止推理，已触发的后录最迟在原观察窗、授权或后录时长任一截止时结束。

告警和图片先按原协议回传。Agent 在主告警确认后，以录像补报正文请求 `POST /internal/algo/v2/events/video/authorize`。仅收到 `AUTHORIZED` 才可将静音 H.264 MP4 上传至 `videos/{eventId}/{evidenceId}.mp4`，单段上限 32 MiB。无可用片段时直接报 `MISSING`，跳过预检和上传。

Agent 向 `POST /internal/algo/v2/events/video` 补报。完整片段为 `READY`，不完整片段为 `PARTIAL`，实际时长使用 `preMs`、`postMs`。平台复核原分配、告警、时段与对象摘要，重复内容幂等，冲突拒收。撤权时冻结原分配的录像截止时间，重新授权后新分配才能采集。授权用户通过 `GET /algorithm/events/{eventId}/video` 回放，支持单段 Range。

[录像回执与响应](schemas/node-alarm-video.schema.json) · [补报示例](examples/node-alarm-video.example.json)

## 任务与节点协议

| 消息 | 使用方式 |
|---|---|
| [任务 TaskSpec 2.2](schemas/task-spec-v2.2.schema.json) · [平台样例](examples/task-spec-v2.2.example.json) · [节点本地样例](examples/task-spec-v2.2-local.example.json) | 现行统一任务契约。新增 `sourceOrigin`（`PLATFORM` / `LOCAL_RTSP` / `LOCAL_FILE`）、本地任务专用的 `localSource`（平台任务为 `null`；节点本地任务 `camera` 为 `null` 且支持 `loopPlayback`）以及可选 `scenarios[].modelCode`；其余调度、采样、推理分辨率、区域、取证与预览结构与平台完全对称。 |
| [任务 TaskSpec 2.1](schemas/task-spec-v2.1.schema.json) · [样例](examples/task-spec-v2.1.example.json) | 兼容历史版本。记录源通道与码流、发布名称、按编码展开的参数、原帧归一化区域、观察计划及分绑定取证。 |
| [TaskSpec 2.0](schemas/task-spec-v2.schema.json) · [下发样例](examples/task-spec-v2.example.json) | 新任务以 `taskScenarioId` 区分绑定，`scenarioCode` 标识双方约定的业务能力。相机、授权码流引用及任务配置在任务内；算法服务解析执行实现。 |
| [任务接单 1.0](schemas/task-admission.schema.json) · [接受](examples/task-admission.example.json) · [拒绝](examples/task-admission-rejected.example.json) | 整份任务检查通过后答复 ACCEPTED。拒绝时返回具体绑定、原编码和原因。回执按任务版本和分配身份匹配，首次有效观察另报实际运行。 |
| [Runtime Event 1.0](schemas/runtime-event.schema.json) | 事件保留原编码、taskScenarioId、taskId、runId、代次和修订，支持同一场景在不同点位独立布控。 |
| [Agent Sync 请求](schemas/agent-sync-request.schema.json) · [响应](schemas/agent-sync-response.schema.json) | 已有 1.0 同步信封继续承载节点能力和分配清单。通过登记协商可解的 TaskSpec 版本，明确支持 2.0 的节点才可以接收按编码发布的新任务。 |
| [历史 TaskSpec 1.0](schemas/task-spec.schema.json) · [原样例](examples/task-spec.example.json) | 按原字段解释历史分配。1.0 的模型、插件和场景发布号不用于推导新任务，不向仅支持 1.0 的节点下发 2.0。 |

同一分配的任务版本与原回执可重放。若同一键对应的任务内容发生冲突，拒绝覆盖。已停用场景禁止新布控；运行中的任务使用发布时的配置快照，迟到事件按原任务绑定入账。若目标节点尚未接入或能力过期，平台显示待确认。若算法服务明确拒绝，则展示其返回的 `UNSUPPORTED_SCENARIO_CODE`（没有此编码）、`SCENARIO_NOT_READY`（已知但当前无法执行）或 `UNSUPPORTED_SCENARIO_PARAMS`。预检和运行的时间点不同，接单回执不代替首帧。协议例中的 `params` 只传双方约定的任务参数。

[节点控制请求 Schema](schemas/node-task-requests.schema.json) · [分配清单 1.1](schemas/agent-sync-response-v1.1.schema.json) · [清单样例](examples/agent-sync-response-v1.1.example.json)

### 任务管理与节点接入

平台在独立的「节点管理 → 算法节点」登记节点 ID、显示名称、协议（HTTP/HTTPS）、管理地址和端口，支持在平台侧直接执行连通检测，并自动签发或轮换该节点的接入凭据（同时兼容部署配置 `platform.algorithm.node-tokens[节点ID]`）。

`POST /internal/algo/v1/nodes/capabilities` 沿用节点凭据及 `X-Agent-Instance`。每个实例上报递增的 sequence、UTC 采集时间、Runtime 状态、模型及其场景和运行任务数。Runtime 不可达时清单和计数均为 null。平台按节点及实例接收最新样本，旧 Agent 可继续使用原注册和同步接口。[能力报文](schemas/node-capability.schema.json) · [能力样例](examples/node-capability.example.json)

节点控制台通过同一路径的 `GET` 读取平台已保存的当前实例视图，返回 `connectionState`、`reportStatus`、`reportedAt`、`scenarios`、`capability` 和 `assignmentCounts`。能力状态为 `PENDING`（尚无报告）、`CURRENT`（已同步）、`REJECTED`（上报被拒）或 `STALE`（最近成功报告已过期）。无成功样本时能力及成功接收时间为 null。被拒样本保留原成功报告，后续有效上报恢复状态。查询其他实例返回 409。

任务页通过会话操作草稿、发布、启停和删除。平台冻结 TaskSpec 2.2 的 UTF-8 字节及 SHA-256。没有兼容节点时，发布成功后进入等待分配。同通道可改码流并复核区域，跨通道复制为新任务。结果和运行引用保留原任务版本，停用和删除均按原分配撤销。

算法节点主动连接平台 HTTP/HTTPS 下的 `/internal/algo/v1`，所有请求携带 `X-Node-Id` 和独立的 Bearer 凭据。每次开机生成实例 UUID，后续取快照、回执、观察窗口、取址和事件请求在 `X-Agent-Instance` 提交它。注册和同步使用正文中的 `instanceId`。同一节点的旧实例仍有心跳或执行租期时，新实例注册返回 409。节点校验任务快照后本地持久化存储并回报 `ACCEPTED`。

| 调用 | 内容 |
|---|---|
| POST /nodes/register | 上报 name、instanceId、taskSpecVersions 和 scenarios（场景编码到参数修订的映射）。节点可以同时登记目录之外的场景编码。原部署配置 `platform.algorithm.scenario-contracts` 继续提供旧场景预设。分配时按已发布的场景编码和修订匹配节点上报的能力。新发布的 standard-1 在平台合并任务覆盖、场景默认和系统推荐值后下发完整的 confidence、holdSeconds 和 cooldownSeconds。历史 none-1 使用空参数。 |
| POST /nodes/sync | 上报 instanceId，以 afterId、afterVersion 游标分页。返回 1.1 清单、服务端时间、assignmentRevision、分配和 hasMore。每页最多 100 项。 |
| GET /nodes/watch | sinceRevision 与可选 seconds（0～25）。提交分配后唤醒同实例内等待的请求，周期同步从数据库补齐变更。 |
| GET /assignments/{id}/versions/{version}/spec 或 /windows | spec 返回原始 JSON 字节和摘要 ETag。推理分辨率只使用 inferenceResolution，指定时包含 width 和 height，原画质为 null。windows 返回从当前时刻起的有限 UTC 半开观察窗口，周期锚定在冻结的 scheduleAnchor。 |
| POST /assignments/{id}/versions/{version}/receipts | 每条回执带 assignmentEpoch 和 sha256。ACCEPTED 表示接单，首次 RUNNING 必须带 runId 和成功观察时间 observedAt，后续续租沿用 runId。两者签发 45 秒租期。已交付的相机连接发生变化时返回 REVOKING，由同步清单安排停旧运行和重新取址。REJECTED、FAILED 携带 reasonCode，STOPPED 确认原分配撤销。 |
| POST /assignments/{id}/versions/{version}/stream | 当前分配在有效租期内按冻结档案兑换地址。含相机用户名密码的地址仅向部署配置 `platform.algorithm.credentialed-stream-nodes` 明确指定的节点发放。静态相机口令遵循相机本身的轮换策略。 |
| POST /events | 携带 eventId、assignmentId、taskVersion、runId、bindingId、observedAt 及可选 evidenceRef。服务端复核原运行的观察时段和取证开关。同事件 ID 同内容重报只保存一条。 |

TaskSpec 和 1.1 同步清单直接返回协议正文，其他成功调用使用平台的 R 外壳。Agent 自带同步进程可登记、守候、核对摘要、持久保存接单和处理撤销。运行及检测结果由实际执行方报告。[节点配置](../algorithm-node/README.md)

在仓库根目录执行离线验证：

```powershell
uv run --project algorithm-node/node-agent --locked python -m pytest contracts/tests -q
```

### 场景扩展参数和设备归属

任务使用 TaskSpec 2.2。节点在注册的场景能力中声明 `standard-2` 即可接收基础参数和扩展的数值、布尔或文本字段，也可处理 `standard-1`。任务显式覆盖优先于场景默认，没有默认值或任务覆盖值的扩展项在 `scenarios[].params` 中省略。实际只下发基础字段时使用 `standard-1`。旧版本重新启动时，平台在新分配上用启动时的场景默认值补全缺失的扩展字段。旧值、已发布配置和正在运行的分配保持冻结。仅支持旧修订的节点仍可执行原来按旧修订发布的任务。

例如场景定义了最小面积与反光过滤，某任务单独调整置信度后，`scenarios[]` 中该绑定的参数片段如下。

```json
{
  "parameterRevision": "standard-2",
  "params": {
    "confidence": 0.7,
    "holdSeconds": 2,
    "cooldownSeconds": 60,
    "minArea": 12,
    "reflect": false
  }
}
```

`camera.cameraId` 标识通道，`camera.deviceId` 标识设备。平台按 `observedAt` 获取设备当时的直属组和祖先链并保存到结果。结果查询返回 `groupId` 和 `rootGroupId`，均为十进制字符串；没有完整历史时为空。节点只上报观察时刻和分配标识。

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
- 上述管理接口已实现；机器接口见上表。Runtime Event 1.0 用于节点内交接。
