package com.streamfusion.platform.storage.configuration.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.streamfusion.platform.storage.configuration.entity.StorageDefault;
import com.streamfusion.platform.storage.configuration.entity.StorageInstance;
import com.streamfusion.platform.storage.configuration.entity.StorageScope;
import com.streamfusion.platform.storage.configuration.mapper.StorageDefaultMapper;
import com.streamfusion.platform.storage.configuration.mapper.StorageInstanceMapper;
import com.streamfusion.platform.storage.configuration.mapper.StorageScopeMapper;
import com.streamfusion.platform.storage.configuration.vo.StorageConfigurationViews;
import com.streamfusion.platform.storage.support.StorageJson;
import java.time.Clock;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

/** 图床/对象存储只读总览汇总服务，供监控总览等外部模块通过服务边界消费，避免直连存储表与快照结构。 */
@Service
@RequiredArgsConstructor
public class StorageOverviewService {
    private static final int MAX_OVERVIEW_INSTANCES = 200;
    private static final int MAX_OVERVIEW_SCOPES = 1000;

    private final StorageInstanceMapper storageInstances;
    private final StorageScopeMapper storageScopes;
    private final StorageDefaultMapper storageDefaults;
    private final StorageConfigurationViews storageViews;
    private final StorageJson storageJson;
    private final Clock clock;

    public Snapshot snapshot() {
        List<StorageInstance> allInstances =
                storageInstances.selectList(
                        new LambdaQueryWrapper<StorageInstance>()
                                .orderByAsc(StorageInstance::getId)
                                .last("LIMIT " + MAX_OVERVIEW_INSTANCES));
        List<StorageScope> allScopes =
                storageScopes.selectList(
                        new LambdaQueryWrapper<StorageScope>()
                                .orderByAsc(StorageScope::getId)
                                .last("LIMIT " + MAX_OVERVIEW_SCOPES));
        StorageDefault defaultRow = storageDefaults.selectById(1L);
        Long defaultScopeId = defaultRow == null ? null : defaultRow.getScopeId();

        Map<Long, List<StorageScope>> scopesByInstance =
                allScopes.stream().collect(Collectors.groupingBy(StorageScope::getInstanceId));

        int writableCount = 0;
        int accessibleCount = 0;
        int abnormalCount = 0;
        int uncheckedCount = 0;
        long totalLogicalBytes = 0L;
        long totalVisibleObjects = 0L;
        var now = clock.instant();

        List<InstanceSummary> items = new ArrayList<>(allInstances.size());
        for (var row : allInstances) {
            boolean writeEnabled = Boolean.TRUE.equals(row.getWriteEnabled());
            if (writeEnabled) writableCount++;

            List<StorageScope> instanceScopes =
                    scopesByInstance.getOrDefault(row.getId(), List.of());
            boolean isDefault =
                    defaultScopeId != null
                            && instanceScopes.stream()
                                    .anyMatch(s -> defaultScopeId.equals(s.getId()));

            var observed = storageViews.observeInstance(row, now);
            String accessStatus = observed.accessStatus();
            if ("ACCESSIBLE".equals(accessStatus)) {
                accessibleCount++;
            } else if ("UNCHECKED".equals(accessStatus)) {
                uncheckedCount++;
            } else {
                abnormalCount++;
            }

            var usage = storageJson.read(row.getUsageSnapshot());
            Long logicalBytes = parseOptionalLong(usage.path("logicalBytes").asText(null));
            Long visibleObjects = parseOptionalLong(usage.path("visibleObjectCount").asText(null));
            if (logicalBytes != null && logicalBytes >= 0) totalLogicalBytes += logicalBytes;
            if (visibleObjects != null && visibleObjects >= 0) {
                totalVisibleObjects += visibleObjects;
            }

            items.add(
                    new InstanceSummary(
                            row.getId().toString(),
                            row.getName(),
                            writeEnabled,
                            accessStatus,
                            observed.freshness(),
                            instanceScopes.size(),
                            isDefault,
                            logicalBytes,
                            visibleObjects,
                            observed.checkedAt()));
        }
        return new Snapshot(
                allInstances.size(),
                writableCount,
                accessibleCount,
                abnormalCount,
                uncheckedCount,
                allScopes.size(),
                totalLogicalBytes,
                totalVisibleObjects,
                items);
    }

    private static Long parseOptionalLong(String value) {
        if (value == null || value.isBlank()) return null;
        try {
            return Long.parseLong(value.strip());
        } catch (NumberFormatException ignored) {
            return null;
        }
    }

    public record Snapshot(
            int instanceCount,
            int writableCount,
            int accessibleCount,
            int abnormalCount,
            int uncheckedCount,
            int scopeCount,
            long totalLogicalBytes,
            long totalVisibleObjects,
            List<InstanceSummary> instances) {}

    public record InstanceSummary(
            String instanceId,
            String name,
            boolean writeEnabled,
            String accessStatus,
            String freshness,
            int scopeCount,
            boolean isDefault,
            Long logicalBytes,
            Long visibleObjects,
            String checkedAt) {}
}
