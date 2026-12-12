package com.streamfusion.platform.algorithm.task.pojo.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

public record NodeSourceHealthDto(
        @Schema(description = "节点上报的视频源健康样本，每批 1 至 64 条") @NotNull @Size(min = 1, max = 64)
                List<@NotNull @Valid Sample> items) {
    public enum State {
        CONNECTING,
        HEALTHY,
        RECONNECTING,
        FAILED,
        UNKNOWN
    }

    public record Sample(
            @Schema(description = "本次任务分配的编号")
                    @NotNull
                    @Pattern(regexp = "[1-9][0-9]{0,18}")
                    @Max(Long.MAX_VALUE)
                    String assignmentId,
            @Schema(description = "任务发布版本") @Positive long taskVersion,
            @Schema(description = "任务分配代次") @Positive long assignmentEpoch,
            @Schema(description = "运行实例标识") @NotNull UUID runId,
            @Schema(description = "节点检测到的视频源连接状态") @NotNull State sourceState,
            @Schema(description = "视频源状态原因码") @Pattern(regexp = "[A-Z][A-Z0-9_]{0,63}")
                    String reasonCode,
            @Schema(description = "视频源进入当前状态的时间") @NotNull Instant changedAt,
            @Schema(description = "最近取得可用视频帧的时间") Instant lastFrameAt,
            @Schema(description = "最近一次成功业务观察的时间") Instant lastObservedAt,
            @Schema(description = "最近一次断流的时间") Instant interruptedAt,
            @Schema(description = "最近一次断流后画面恢复的时间") Instant recoveredAt,
            @Schema(description = "当前运行内递增的样本序号，用于过滤重复和乱序上报") @Positive long sequence) {}
}
