package com.streamfusion.platform.algorithm.task.pojo.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Positive;
import java.time.Instant;
import java.util.UUID;

public record NodeReceiptDto(
        @Schema(description = "节点报告的分配状态") @NotNull NodeReceiptState state,
        @Schema(description = "任务分配的代次") @Positive long assignmentEpoch,
        @Schema(description = "任务快照原始字节的 SHA-256 十六进制摘要") @NotNull @Pattern(regexp = "[a-f0-9]{64}")
                String sha256,
        @Schema(description = "本次实际执行的运行 ID") UUID runId,
        @Schema(description = "节点回报的拒绝或失败原因码") @Pattern(regexp = "[A-Z][A-Z0-9_]{0,63}")
                String reasonCode,
        @Schema(description = "实际观察到画面的时间") Instant observedAt) {}
