# Platform API 开发约定

## 包与依赖

先按业务归属定位模块，再按职责放类。普通管理功能以 [system/menu](src/main/java/com/streamfusion/platform/system/menu/) 为样例。算法任务与节点使用同一个平台应用，用户接口与机器接口分别走自己的认证和控制器。

| 目录 | 放置内容 |
|---|---|
| `controller/` | HTTP 路由、请求绑定、响应、入口权限和 OpenAPI 描述。 |
| `service/`、`service/impl/` | 对外业务接口及其实现。事务、写入前的权限复查、并发和审计由业务服务负责。内部协作者直接按职责注入，有调用方再提取接口。 |
| `pojo/entity/` | 对应数据库行的对象。单主键实体显式声明表和主键。 |
| `pojo/dto/`、`pojo/vo/` | 输入与输出。为对外字段提供 OpenAPI 中文说明，标明 ID 所属对象、时间边界和数值单位。列表筛选继承公共分页入参，列表响应沿用公共分页输出。 |
| `mapper/` | 持久化接口、相配的 XML 和仅供持久化使用的投影。 |
| `config/`、`security/` | 已被使用的配置绑定、认证与安全适配。协议、调度和执行组件按真实职责命名。 |

## 选择数据访问方式

| 操作 | 首选方式 | 项目样例 |
|---|---|---|
| 按单主键读取、插入、修改或删除 | 继承 `BaseMapper<Entity>`，使用 `selectById`、`insert`、`updateById` 等。 | [事件结果 Mapper](src/main/java/com/streamfusion/platform/algorithm/task/mapper/TaskResultMapper.java) |
| 单表条件查询、只更新指定列或显式写 NULL | 使用类型安全的 Lambda Wrapper。多处复用的短操作可在 Mapper 定义具名方法。 | [任务 Mapper](src/main/java/com/streamfusion/platform/algorithm/task/mapper/AlgorithmTaskMapper.java) |
| 已有复合主键、批量维护关系、跨表可见范围、分配者和租约条件、数据库原子运算 | 使用具名 Mapper 方法和参数绑定。SQL 放在同包 XML，方法与查询范围对应。联合键的各列都参与身份判断。 | [操作幂等键](src/main/java/com/streamfusion/platform/algorithm/task/mapper/TaskOperationMapper.xml)、[相机范围内的任务和结果](src/main/java/com/streamfusion/platform/algorithm/task/mapper/TaskListMapper.xml) |
| 初始化、已有库升级、启动结构检查 | 逐表 SQL、增量脚本和元数据检查分别维护，启动阶段只读校验。 | [数据库维护入口](sql/README.md) |

`updateById` 适合只改非空字段；要清空码流、运行标识或观察时间时显式 `set(..., null)`。更新关系、状态或版本时，应保留原有事务、锁、权限筛选和幂等条件。只负责跨表读取的 Mapper 可以直接声明查询；通用 CRUD 使用真实主键。

## 预览节点与媒体执行

平台侧的 `media.preview.node.repository` 维护平台 MySQL 中的预览预留、观看归属和操作记录。[预留账本](src/main/java/com/streamfusion/platform/media/preview/node/repository/PreviewReservationLedger.java)在短事务里锁定码流、共享源和节点，完成预留、就绪或释放。[ZLM 直连执行器](src/main/java/com/streamfusion/platform/media/preview/node/service/ZlmDirectExecutor.java)在事务外发出媒体请求。创建前写入操作记录，关闭共享源时由最后一位观看者持有预留，直至媒体端确认且迟到创建的保护期已过。

独立的 `com.streamfusion.previewnode` 进程在自己的工作目录保存[本机操作记录](src/main/java/com/streamfusion/previewnode/PreviewNodeJournal.java)。排障时先确认所查的是平台的观看归属，还是节点收到的远程命令。
