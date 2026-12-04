package com.streamfusion.platform.algorithm.task.pojo.dto;

import io.swagger.v3.oas.annotations.media.Schema;

public record TaskVersionDto(@Schema(description = "编辑版本号，用于并发校验") String version) {}
