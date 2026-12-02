package com.streamfusion.platform.monitor.overview.pojo.vo;

import com.streamfusion.platform.media.preview.PreviewModels;
import com.streamfusion.platform.monitor.server.pojo.vo.ResourceTrendPoint;
import com.streamfusion.platform.monitor.server.pojo.vo.ServerSnapshotVo;
import io.swagger.v3.oas.annotations.media.Schema;
import java.time.Instant;
import java.util.List;

/** Read-only monitoring overview snapshot with per-section authorization and local degradation. */
public record MonitorOverviewVo(
        @Schema(description = "聚合生成时间") Instant generatedAt,
        @Schema(description = "操作与登录趋势窗口天数（7 或 14）") int trendDays,
        @Schema(description = "综合状态：HEALTHY、DEGRADED、UNAVAILABLE") String overallStatus,
        @Schema(description = "运行环境与核心服务区块（需 server 模块权限）") Section<SystemOverview> system,
        @Schema(description = "预览容量与媒体节点区块（容量需 server 或 camera，节点明细需 server）")
                Section<PreviewOverview> preview,
        @Schema(description = "图床实例与纳管范围区块（需 storage 模块权限）") Section<StorageOverview> storage,
        @Schema(description = "相机资产与巡检观测区块（需 camera 模块权限，非超管按授权范围统计）")
                Section<CameraOverview> camera,
        @Schema(description = "操作审计、登录与安全状态区块（需 audit 模块权限）")
                Section<OperationsOverview> operations,
        @Schema(description = "用户、权限配置与在线会话区块（按子模块分别裁剪）") Section<GovernanceOverview> governance) {

    public record Section<T>(
            @Schema(description = "当前用户是否具备查看该区块的权限") boolean authorized,
            @Schema(description = "区块状态：READY、DEGRADED、UNAVAILABLE、DENIED") String status,
            @Schema(description = "降级或不可用原因编码") String reasonCode,
            @Schema(description = "区块数据，未授权或不可用时为空") T data) {
        public static <T> Section<T> denied() {
            return new Section<>(false, "DENIED", null, null);
        }

        public static <T> Section<T> ready(T data) {
            return new Section<>(true, "READY", null, data);
        }

        public static <T> Section<T> degraded(String reasonCode, T data) {
            return new Section<>(true, "DEGRADED", reasonCode, data);
        }

        public static <T> Section<T> unavailable(String reasonCode) {
            return new Section<>(true, "UNAVAILABLE", reasonCode, null);
        }
    }

    public record NameCount(
            @Schema(description = "维度名称或编码") String name, @Schema(description = "数量") long count) {}

    public record ServiceSummary(
            @Schema(description = "配置服务总数") int total,
            @Schema(description = "运行中或可达服务数") int healthy,
            @Schema(description = "异常或不可达服务数") int unhealthy,
            @Schema(description = "未配置服务数") int notConfigured) {}

    public record SystemOverview(
            @Schema(description = "最近成功采集时间") Instant sampledAt,
            @Schema(description = "是否为过期快照") boolean stale,
            @Schema(description = "主机采集状态：READY、UNAVAILABLE") String state,
            @Schema(description = "运行环境资源快照") ServerSnapshotVo.Host host,
            @Schema(description = "Platform API JVM 快照") ServerSnapshotVo.Jvm jvm,
            @Schema(description = "GPU 采集状态") String gpuStatus,
            @Schema(description = "本机 NVIDIA GPU 列表") List<ServerSnapshotVo.Gpu> gpus,
            @Schema(description = "项目核心服务探测列表") List<ServerSnapshotVo.ProjectService> services,
            @Schema(description = "核心服务健康汇总") ServiceSummary serviceSummary,
            @Schema(description = "近 30 分钟有界内存资源趋势（最多 60 个样本点）")
                    List<ResourceTrendPoint> resourceTrend) {}

    public record NodeSummary(
            @Schema(description = "已配置节点总数") int total,
            @Schema(description = "本机节点数") int localCount,
            @Schema(description = "受管预览节点数") int managedCount,
            @Schema(description = "直连 ZLM 节点数") int zlmDirectCount,
            @Schema(description = "实际观测就绪节点数") int readyCount,
            @Schema(description = "期望排空模式节点数") int drainingCount,
            @Schema(description = "观测异常或未知节点数") int abnormalCount) {}

    public record NodeItem(
            @Schema(description = "节点标识") String nodeId,
            @Schema(description = "节点名称") String name,
            @Schema(description = "节点类型：LOCAL、MANAGED、ZLM_DIRECT") String kind,
            @Schema(description = "期望调度模式：LOCAL、REMOTE、DRAINING") String desiredMode,
            @Schema(description = "实际观测状态：READY、UNKNOWN、UNREACHABLE 等") String actualState,
            @Schema(description = "异常原因编码") String reasonCode,
            @Schema(description = "当前观看人数") int viewers,
            @Schema(description = "最大观看上限") int maxViewers,
            @Schema(description = "当前转码路数") int transcodes,
            @Schema(description = "最大转码上限") int maxTranscodes,
            @Schema(description = "当前拉流源数量") int sources,
            @Schema(description = "最大拉流源上限") int maxSources,
            @Schema(description = "观测到的 ZLM 版本") String zlmVersion,
            @Schema(description = "最近观测时间") Instant observedAt) {}

    public record PreviewOverview(
            @Schema(description = "全站预览与转码容量摘要") PreviewModels.Capacity capacity,
            @Schema(description = "是否授权查看节点级分布明细") boolean nodeDetailsAuthorized,
            @Schema(description = "节点统计汇总，无 server 权限时为空") NodeSummary nodeSummary,
            @Schema(description = "节点运行态与期望态明细列表") List<NodeItem> nodes) {}

    public record StorageInstanceItem(
            @Schema(description = "实例 ID") String instanceId,
            @Schema(description = "实例名称") String name,
            @Schema(description = "期望写入开关") boolean writeEnabled,
            @Schema(description = "最近检测访问状态：ACCESSIBLE、UNREACHABLE、AUTH_FAILED、UNCHECKED")
                    String accessStatus,
            @Schema(description = "检测结果新鲜度：FRESH、STALE、CONFIG_CHANGED、UNAVAILABLE")
                    String freshness,
            @Schema(description = "纳管范围数量") int scopeCount,
            @Schema(description = "是否包含默认目标范围") boolean isDefault,
            @Schema(description = "最近扫描逻辑字节数，未扫描时为空") Long logicalBytes,
            @Schema(description = "最近扫描对象数量，未扫描时为空") Long visibleObjects,
            @Schema(description = "最近检测完成时间字符串") String checkedAt) {}

    public record StorageOverview(
            @Schema(description = "图床实例总数") int instanceCount,
            @Schema(description = "开启写入的实例数") int writableCount,
            @Schema(description = "最近检测可达实例数") int accessibleCount,
            @Schema(description = "最近检测异常实例数") int abnormalCount,
            @Schema(description = "尚未检测或配置变更待检实例数") int uncheckedCount,
            @Schema(description = "纳管范围总数") int scopeCount,
            @Schema(description = "已扫描逻辑总字节数") long totalLogicalBytes,
            @Schema(description = "已扫描对象总数") long totalVisibleObjects,
            @Schema(description = "图床实例摘要列表") List<StorageInstanceItem> instances) {}

    public record LifecycleCounts(
            @Schema(description = "启用数量") long enabled,
            @Schema(description = "停用数量") long disabled,
            @Schema(description = "待归档数量") long pendingAssignment) {}

    public record ObservationCounts(
            @Schema(description = "观测口径：CONTROL / UPSTREAM 最近巡检快照") String layer,
            @Schema(description = "最近巡检可访问（在线）数量") long accessible,
            @Schema(description = "最近巡检失败（离线）数量") long failed,
            @Schema(description = "不支持该探测方式数量") long unsupported,
            @Schema(description = "从未巡检数量") long neverChecked,
            @Schema(description = "最近一次巡检观测时间") Instant latestObservedAt) {}

    public record CameraOverview(
            @Schema(description = "是否受限于当前用户的相机授权范围") boolean scopedToUser,
            @Schema(description = "可见设备总数") long deviceCount,
            @Schema(description = "可见通道总数") long channelCount,
            @Schema(description = "可见分组数量") long groupCount,
            @Schema(description = "通道生命周期分布") LifecycleCounts channelLifecycle,
            @Schema(description = "通道最近巡检观测在线分布") ObservationCounts observation,
            @Schema(description = "设备品牌分布") List<NameCount> brands,
            @Schema(description = "接入类别分布") List<NameCount> accessCategories) {}

    public record TodayOperations(
            @Schema(description = "今日操作总数") long total,
            @Schema(description = "今日成功次数") long success,
            @Schema(description = "今日失败次数") long failure,
            @Schema(description = "今日拒绝次数") long denied) {}

    public record DailyTrendPoint(
            @Schema(description = "北京时间自然日 yyyy-MM-dd") String date,
            @Schema(description = "操作成功次数") long successCount,
            @Schema(description = "操作失败次数") long failureCount,
            @Schema(description = "操作拒绝次数") long deniedCount,
            @Schema(description = "成功登录次数") long loginCount) {}

    public record FailureItem(
            @Schema(description = "审计记录 ID") String id,
            @Schema(description = "操作动作") String action,
            @Schema(description = "目标模块类型") String targetType,
            @Schema(description = "执行结果：FAILURE、DENIED") String result,
            @Schema(description = "失败原因码") String reasonCode,
            @Schema(description = "操作人展示名") String actorName,
            @Schema(description = "发生时间") Instant createdAt) {}

    public record OperationsOverview(
            @Schema(description = "今日操作汇总（北京时间自然日）") TodayOperations todayOperations,
            @Schema(description = "今日登录成功次数") long todayLogins,
            @Schema(description = "当前生效 IP 封禁数") long activeIpBlocks,
            @Schema(description = "安全告警留存数量（仅超级管理员可见）") Integer securityAlertCount,
            @Schema(description = "近 N 天操作与登录每日趋势") List<DailyTrendPoint> dailyTrend,
            @Schema(description = "近 N 天高频操作模块 Top 6") List<NameCount> topTargetTypes,
            @Schema(description = "最近 5 条失败或拒绝操作记录") List<FailureItem> recentFailures) {}

    public record UserStats(
            @Schema(description = "账号总数") long total,
            @Schema(description = "正常可用账号数") long enabled,
            @Schema(description = "待首次改密账号数") long pendingPassword,
            @Schema(description = "已停用账号数") long disabled,
            @Schema(description = "当前处于登录锁定状态的账号数") long locked) {}

    public record PermissionStats(
            @Schema(description = "角色总数，无 role 权限时为空") Long roleTotal,
            @Schema(description = "启用角色数，无 role 权限时为空") Long roleEnabled,
            @Schema(description = "启用页面菜单数，无 menu 权限时为空") Long enabledPageCount,
            @Schema(description = "页面菜单总数，无 menu 权限时为空") Long totalPageCount,
            @Schema(description = "已分配相机授权的账户数，无 camera_scope 权限时为空")
                    Long cameraScopeAccountCount) {}

    public record OnlineUsersStats(
            @Schema(description = "统计状态：READY、TRUNCATED、UNAVAILABLE") String status,
            @Schema(description = "Redis 中已认证活跃会话数，不可用时为空") Integer activeSessionCount,
            @Schema(description = "去重在线账号数，无法解析或不可用时为空") Integer distinctUserCount,
            @Schema(description = "是否达到安全扫描上限而截断") boolean truncated) {}

    public record GovernanceOverview(
            @Schema(description = "用户账号统计，无 user 权限时为空") UserStats users,
            @Schema(description = "部门总数，无 department 权限时为空") Long departmentCount,
            @Schema(description = "权限配置统计（角色 / 启用页面 / 相机授权账户）") PermissionStats permissions,
            @Schema(description = "在线用户统计（Redis 有界会话扫描），需 user/audit 或超管")
                    OnlineUsersStats onlineUsers) {}
}
