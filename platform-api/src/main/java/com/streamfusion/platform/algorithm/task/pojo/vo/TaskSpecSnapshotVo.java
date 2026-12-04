package com.streamfusion.platform.algorithm.task.pojo.vo;

import io.swagger.v3.oas.annotations.media.Schema;
import java.time.Instant;
import java.util.List;

public record TaskSpecSnapshotVo(
        @Schema(description = "冻结的任务快照内容") String content,
        @Schema(description = "任务快照原始字节的 SHA-256 十六进制摘要") String sha256,
        @Schema(description = "授权窗口的截止时间") Instant validUntil,
        @Schema(description = "允许观察的 UTC 时间窗") List<ObservationWindowVo> windows) {}
