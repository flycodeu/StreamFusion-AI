package com.streamfusion.platform.algorithm.task.pojo.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import java.time.Instant;
import java.util.UUID;

public record NodeDetectionDto(
        @Schema(description = "节点生成的检测事件唯一 ID") @NotNull UUID eventId,
        @Schema(description = "平台分配 ID") @NotBlank String assignmentId,
        @Schema(description = "发布时冻结的任务版本号") @Positive long taskVersion,
        @Schema(description = "本次实际执行的运行 ID") @NotBlank String runId,
        @Schema(description = "产生事件的任务内场景绑定 ID") @NotBlank String bindingId,
        @Schema(description = "实际观察到画面的时间") @NotNull Instant observedAt,
        @Schema(description = "可选的证据引用 ID") UUID evidenceRef) {}
