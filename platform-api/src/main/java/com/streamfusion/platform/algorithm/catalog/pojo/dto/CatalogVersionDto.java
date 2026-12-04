package com.streamfusion.platform.algorithm.catalog.pojo.dto;

import io.swagger.v3.oas.annotations.media.Schema;

public record CatalogVersionDto(@Schema(description = "编辑版本号，用于并发校验") String version) {}
