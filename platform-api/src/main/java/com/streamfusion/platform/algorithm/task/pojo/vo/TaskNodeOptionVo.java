package com.streamfusion.platform.algorithm.task.pojo.vo;

import io.swagger.v3.oas.annotations.media.Schema;
import java.util.Map;

public record TaskNodeOptionVo(
        @Schema(description = "节点 ID") String id,
        @Schema(description = "节点名称") String name,
        @Schema(description = "最近心跳是否在在线判定时限内") boolean online,
        @Schema(description = "Runtime 自报运行中任务数") Integer runningTasks,
        @Schema(description = "平台已分配在途及运行任务数") int assignedTasks,
        @Schema(description = "节点并发参考软上限（可选）") Integer maxTasks,
        @Schema(description = "节点调度状态：ACTIVE/DRAINING/DISABLED") String schedulable,
        @Schema(description = "Runtime 状态：ONLINE/UNAVAILABLE") String runtimeState,
        @Schema(description = "节点 CPU 使用率（%）") Double cpuPercent,
        @Schema(description = "节点内存使用率（%）") Double memoryPercent,
        @Schema(description = "节点 GPU 使用率（%）") Double gpuPercent,
        @Schema(description = "节点显存使用率（%）") Double vramPercent,
        @Schema(description = "节点准入负荷状态") String admissionStatus,
        @Schema(description = "可用场景是否依赖目标跟踪，缺失表示未知") Map<String, Boolean> scenarioTracking) {}
