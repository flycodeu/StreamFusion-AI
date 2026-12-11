package com.streamfusion.platform.algorithm.task.pojo.entity;

import java.time.LocalDateTime;

public record TaskVersionEntity(
        long taskId,
        long taskVersion,
        long cameraId,
        Long streamProfileId,
        String targetNodeId,
        String configJson,
        long publishedBy,
        LocalDateTime publishedAt) {}
