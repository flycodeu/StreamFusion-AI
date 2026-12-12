package com.streamfusion.platform.algorithm.task.pojo.entity;

import java.time.LocalDateTime;

public record TaskAssignmentEntity(
        long id,
        long version,
        long epoch,
        long task,
        String state,
        String sha,
        String sourceFingerprint,
        String run,
        String reason,
        LocalDateTime accepted,
        LocalDateTime started,
        LocalDateTime lease,
        LocalDateTime videoRevokedAt) {}
