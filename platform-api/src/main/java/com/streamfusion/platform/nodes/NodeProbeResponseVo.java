package com.streamfusion.platform.nodes;

import io.swagger.v3.oas.annotations.media.Schema;

public record NodeProbeResponseVo(
        @Schema(description = "探测后的节点档案") NodeRecord node,
        @Schema(description = "本次健康探测结果") NodeProbeResult probe) {}
