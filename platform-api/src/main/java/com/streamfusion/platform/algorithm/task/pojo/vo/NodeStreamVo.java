package com.streamfusion.platform.algorithm.task.pojo.vo;

import io.swagger.v3.oas.annotations.media.Schema;

public record NodeStreamVo(@Schema(description = "该分配可用的流地址") String url) {
    @Override
    public String toString() {
        return "NodeStreamVo[redacted]";
    }
}
