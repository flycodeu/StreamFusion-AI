package com.streamfusion.platform.algorithm.task.pojo.vo;

import io.swagger.v3.oas.annotations.media.Schema;
import java.time.LocalDateTime;

public record TaskRunVo(
        @Schema(description = "平台分配 ID") String assignmentId,
        @Schema(description = "任务分配的代次") long epoch,
        @Schema(description = "发布时冻结的任务版本号") String taskVersion,
        @Schema(description = "承接该分配的算法节点 ID") String nodeId,
        @Schema(description = "节点报告的分配状态") String state,
        @Schema(description = "本次实际执行的运行 ID") String runId,
        @Schema(description = "任务快照原始字节的 SHA-256 十六进制摘要") String sha256,
        @Schema(description = "节点报告开始运行的时间") LocalDateTime startedAt,
        @Schema(description = "该分配停止执行的时间") LocalDateTime stoppedAt,
        @Schema(description = "最近一次执行租约的截止时间") LocalDateTime leaseUntil,
        @Schema(description = "节点回报的拒绝或失败原因码") String reasonCode) {}
