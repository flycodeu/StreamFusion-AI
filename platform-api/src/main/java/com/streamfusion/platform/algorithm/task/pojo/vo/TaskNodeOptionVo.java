package com.streamfusion.platform.algorithm.task.pojo.vo;

import io.swagger.v3.oas.annotations.media.Schema;

public record TaskNodeOptionVo(
        @Schema(description = "节点 ID") String id,
        @Schema(description = "节点名称") String name,
        @Schema(description = "最近心跳是否在在线判定时限内") boolean online) {}
