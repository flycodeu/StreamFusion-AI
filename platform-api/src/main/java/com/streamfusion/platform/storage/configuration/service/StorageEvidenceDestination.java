package com.streamfusion.platform.storage.configuration.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.streamfusion.platform.common.exception.BusinessException;
import com.streamfusion.platform.common.exception.ErrorCode;
import com.streamfusion.platform.storage.configuration.entity.StorageDefault;
import com.streamfusion.platform.storage.configuration.entity.StorageInstance;
import com.streamfusion.platform.storage.configuration.entity.StorageScope;
import com.streamfusion.platform.storage.configuration.mapper.StorageDefaultMapper;
import com.streamfusion.platform.storage.configuration.mapper.StorageScopeMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

/** Locks the current evidence destination inside the caller's reservation transaction. */
@Service
@RequiredArgsConstructor
public class StorageEvidenceDestination {
    private final StorageConfigurationService storage;
    private final StorageDefaultMapper defaults;
    private final StorageScopeMapper scopes;

    public record Destination(
            long instanceId,
            long scopeId,
            String bucket,
            String prefix,
            long endpointRevision,
            boolean writeEnabled,
            String endpoint) {}

    public Destination lockDefault() {
        StorageDefault selected = storage.defaultRow();
        if (selected.getScopeId() == null)
            throw BusinessException.error(ErrorCode.DEPENDENCY_UNAVAILABLE)
                    .diagnosed("EVIDENCE_STORE_NOT_SELECTED");
        StorageScope candidate = storage.scope(selected.getScopeId());
        StorageInstance instance = storage.lock(candidate.getInstanceId());
        StorageDefault currentDefault =
                defaults.selectOne(
                        new LambdaQueryWrapper<StorageDefault>()
                                .eq(StorageDefault::getId, 1L)
                                .last("FOR UPDATE"));
        if (currentDefault == null || !candidate.getId().equals(currentDefault.getScopeId()))
            throw BusinessException.error(ErrorCode.CONFLICT).diagnosed("EVIDENCE_STORE_CHANGED");
        StorageScope scope =
                scopes.selectOne(
                        new LambdaQueryWrapper<StorageScope>()
                                .eq(StorageScope::getId, candidate.getId())
                                .last("FOR UPDATE"));
        if (scope == null || !scope.getInstanceId().equals(instance.getId()))
            throw BusinessException.error(ErrorCode.CONFLICT).diagnosed("EVIDENCE_SCOPE_CHANGED");
        return new Destination(
                instance.getId(),
                scope.getId(),
                scope.getBucket(),
                scope.getPrefix(),
                instance.getVersion() + 1,
                Boolean.TRUE.equals(instance.getWriteEnabled()),
                instance.getEndpoint());
    }
}
