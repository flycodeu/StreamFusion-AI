package com.streamfusion.platform.algorithm.task.pojo.vo;

import io.swagger.v3.oas.annotations.media.Schema;
import java.time.Instant;

public record NodeReceiptVo(
        @Schema(description = "平台本次确认的分配状态") String state,
        @Schema(description = "本次执行租约的截止时间") Instant leaseExpiresAt) {}
