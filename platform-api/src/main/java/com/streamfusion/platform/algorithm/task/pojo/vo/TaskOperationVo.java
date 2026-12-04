package com.streamfusion.platform.algorithm.task.pojo.vo;

import io.swagger.v3.oas.annotations.media.Schema;

public record TaskOperationVo(
        @Schema(description = "原操作对应的幂等回执") TaskOperationReceiptVo receipt,
        @Schema(description = "查询时任务的实际状态，可用于跟踪停止或删除后的清理") String cleanupState) {}
