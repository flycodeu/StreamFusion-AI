package com.streamfusion.platform.monitor.server.pojo.vo;

import io.swagger.v3.oas.annotations.media.Schema;
import java.time.Instant;

/** Bounded in-memory sample point for the recent host and JVM utilization trend. */
public record ResourceTrendPoint(
        @Schema(description = "采集时间") Instant sampledAt,
        @Schema(description = "运行环境 CPU 使用率百分比，不可用时为空") Double hostCpuPercent,
        @Schema(description = "运行环境内存使用率百分比，不可用时为空") Double hostMemoryPercent,
        @Schema(description = "JVM 进程 CPU 使用率百分比，不可用时为空") Double jvmCpuPercent,
        @Schema(description = "JVM 堆内存使用率百分比，不可用时为空") Double jvmHeapPercent) {}
