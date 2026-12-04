package com.streamfusion.platform.algorithm.task.pojo.vo;

import io.swagger.v3.oas.annotations.media.Schema;

public record NodeAssignmentVo(
        @Schema(description = "平台分配 ID") String assignmentId,
        @Schema(description = "发布时冻结的任务版本号") long taskVersion,
        @Schema(description = "任务分配的代次") long assignmentEpoch,
        @Schema(description = "任务 ID") String taskId,
        @Schema(description = "平台期望状态") String desiredState,
        @Schema(description = "分配当前的接单、运行或撤销状态") String state,
        @Schema(description = "任务快照原始字节的 SHA-256 十六进制摘要") String sha256,
        @Schema(description = "本次实际执行的运行 ID") String runId) {}
