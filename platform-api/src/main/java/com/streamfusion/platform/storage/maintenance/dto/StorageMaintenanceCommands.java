package com.streamfusion.platform.storage.maintenance.dto;

import java.util.List;

public final class StorageMaintenanceCommands {
    private StorageMaintenanceCommands() {}

    public record ObjectSelection(String key, String objectToken) {}

    public record Cleanup(
            Long instanceVersion,
            Long scopeVersion,
            String mode,
            List<ObjectSelection> objects,
            String relativePrefix,
            java.time.Instant modifiedBefore,
            Integer maxDeleteObjects,
            Long maxDeleteBytes,
            Long ruleId,
            Long ruleVersion,
            String idempotencyKey) {}

    public record Rule(
            String name,
            String relativePrefix,
            int retentionDays,
            String scheduleTime,
            int maxDeleteObjects,
            long maxDeleteBytes,
            Long version,
            String idempotencyKey) {}

    public record Enabled(Long version, boolean enabled, Long validationPlanId) {}
}
