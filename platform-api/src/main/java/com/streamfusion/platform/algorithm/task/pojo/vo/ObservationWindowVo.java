package com.streamfusion.platform.algorithm.task.pojo.vo;

import io.swagger.v3.oas.annotations.media.Schema;
import java.time.Instant;

public record ObservationWindowVo(
        @Schema(description = "观察窗口起点（含）") Instant start,
        @Schema(description = "观察窗口终点（不含）") Instant end) {}
