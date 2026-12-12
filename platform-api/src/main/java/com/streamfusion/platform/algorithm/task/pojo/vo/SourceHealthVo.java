package com.streamfusion.platform.algorithm.task.pojo.vo;

import io.swagger.v3.oas.annotations.media.Schema;
import java.time.LocalDateTime;

/** Latest sample for the current running assignment. Expiry never affects the lease. */
public record SourceHealthVo(
        @Schema(description = "视频源连接状态，连续 30 秒未收到新样本时显示 UNKNOWN") String sourceState,
        @Schema(description = "视频源状态原因码，样本过期时为 SOURCE_HEALTH_STALE") String reasonCode,
        @Schema(description = "节点最近上报的视频源状态变更时间") LocalDateTime changedAt,
        @Schema(description = "最近取得可用视频帧的时间") LocalDateTime lastFrameAt,
        @Schema(description = "最近一次成功业务观察的时间") LocalDateTime lastObservedAt,
        @Schema(description = "最近一次断流的时间") LocalDateTime interruptedAt,
        @Schema(description = "最近一次断流后画面恢复的时间") LocalDateTime recoveredAt,
        @Schema(description = "平台收到最近一次有效样本的时间") LocalDateTime reportedAt) {
    public SourceHealthVo at(LocalDateTime now) {
        if (reportedAt.plusSeconds(30).isAfter(now)) return this;
        return new SourceHealthVo(
                "UNKNOWN",
                "SOURCE_HEALTH_STALE",
                changedAt,
                lastFrameAt,
                lastObservedAt,
                interruptedAt,
                recoveredAt,
                reportedAt);
    }
}
