package com.streamfusion.platform.algorithm.task.pojo.vo;

import io.swagger.v3.oas.annotations.media.Schema;
import java.time.Instant;
import java.util.List;

public record ObservationGrantVo(
        @Schema(description = "授权窗口的截止时间") Instant validUntil,
        @Schema(description = "允许观察的 UTC 时间窗") List<ObservationWindowVo> windows) {}
