package com.streamfusion.platform.algorithm.task.pojo.vo;

import io.swagger.v3.oas.annotations.media.Schema;

public record TaskOperationReceiptVo(
        @Schema(description = "客户端生成的幂等操作 ID") String operationId,
        @Schema(description = "任务 ID") String taskId,
        @Schema(description = "操作完成后的任务编辑版本号") String version,
        @Schema(description = "平台期望状态") String desiredState,
        @Schema(description = "操作完成时的任务实际状态") String actualState) {}
