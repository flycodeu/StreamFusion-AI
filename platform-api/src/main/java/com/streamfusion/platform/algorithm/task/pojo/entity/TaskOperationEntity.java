package com.streamfusion.platform.algorithm.task.pojo.entity;

import java.time.LocalDateTime;

public record TaskOperationEntity(
        long actorId,
        String operationId,
        long taskId,
        long cameraId,
        Long previousCameraId,
        String requestSha256,
        String responseJson,
        LocalDateTime createdAt) {}
