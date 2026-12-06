package com.streamfusion.platform.nodes;

import io.swagger.v3.oas.annotations.media.Schema;

public record NodeProvisionVo(
        @Schema(description = "当前节点档案") NodeRecord node,
        @Schema(description = "仅本次签发时展示的节点接入凭据") String accessToken) {}
