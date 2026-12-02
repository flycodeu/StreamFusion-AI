package com.streamfusion.platform.storage.configuration.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.streamfusion.platform.common.exception.BusinessException;
import com.streamfusion.platform.common.exception.ErrorCode;
import com.streamfusion.platform.storage.configuration.dto.StorageConfigurationCommands;
import com.streamfusion.platform.storage.configuration.entity.StorageDefault;
import com.streamfusion.platform.storage.configuration.entity.StorageInstance;
import com.streamfusion.platform.storage.configuration.entity.StorageScope;
import com.streamfusion.platform.storage.configuration.mapper.StorageDefaultMapper;
import com.streamfusion.platform.storage.configuration.mapper.StorageInstanceMapper;
import com.streamfusion.platform.storage.configuration.mapper.StorageScopeMapper;
import com.streamfusion.platform.storage.configuration.vo.StorageConfigurationViews;
import com.streamfusion.platform.storage.maintenance.entity.StorageCleanupRule;
import com.streamfusion.platform.storage.maintenance.mapper.StorageCleanupRuleMapper;
import com.streamfusion.platform.storage.support.StorageAccess;
import com.streamfusion.platform.storage.support.StorageJson;
import com.streamfusion.platform.storage.support.StorageRules;
import com.streamfusion.platform.storage.support.StorageSecrets;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Manages storage scopes, instance write switches, and the global default target scope. */
@Service
@RequiredArgsConstructor
public class StorageScopeService {
    private final StorageConfigurationService configuration;
    private final StorageInstanceMapper instances;
    private final StorageScopeMapper scopes;
    private final StorageDefaultMapper defaults;
    private final StorageCleanupRuleMapper rules;
    private final StorageConfigurationViews views;
    private final StorageSecrets secrets;
    private final StorageAccess access;
    private final StorageJson json;

    @Transactional
    public Map<String, Object> addScope(
            long id, long version, StorageConfigurationCommands.Scope input, String requestKey) {
        long actor = access.actor();
        var row = configuration.lock(id);
        var request = Map.of("id", id, "version", version, "scope", input);
        var previous = configuration.savedConfiguration("SCOPE_SAVE", requestKey, request);
        if (previous != null) {
            var result = new LinkedHashMap<String, Object>();
            json.read(previous.getResultJson())
                    .fields()
                    .forEachRemaining(entry -> result.put(entry.getKey(), entry.getValue()));
            return result;
        }
        StorageRules.version(version, row.getVersion());
        configuration.busy(id);
        access.recheck(actor);
        if (configuration.scopes(id).size() >= 20)
            throw BusinessException.error(ErrorCode.RATE_LIMITED);
        var child = configuration.insertScope(row, input);
        row.setVersion(row.getVersion() + 1);
        instances.updateById(row);
        var result =
                Map.of("scope", views.scope(child), "instanceVersion", row.getVersion().toString());
        configuration.recordConfiguration(id, "SCOPE_SAVE", requestKey, request, result);
        configuration.auditConfiguration(
                "STORAGE_SCOPE",
                child.getId(),
                "CREATE",
                child.getBucket() + "/" + child.getPrefix());
        return result;
    }

    @Transactional
    public Map<String, Object> editScope(long id, StorageConfigurationCommands.ScopeEdit input) {
        long actor = access.actor();
        var row = configuration.lock(configuration.scope(id).getInstanceId());
        var child = configuration.scope(id);
        StorageRules.version(input.instanceVersion(), row.getVersion());
        StorageRules.version(input.version(), child.getVersion());
        configuration.busy(row.getId());
        access.recheck(actor);
        if (!"READ_ONLY".equals(input.managementMode()))
            throw BusinessException.error(ErrorCode.STORAGE_DELETE_UNSUPPORTED);
        child.setDisplayName(StorageRules.text(input.displayName(), 64, false));
        child.setProbePrefix(StorageRules.prefix(input.probePrefix()));
        if (!child.getProbePrefix().isEmpty()
                && !child.getProbePrefix().startsWith(child.getPrefix()))
            throw StorageRules.invalid();
        child.setVersion(child.getVersion() + 1);
        scopes.updateById(child);
        row.setVersion(row.getVersion() + 1);
        instances.updateById(row);
        configuration.auditConfiguration(
                "STORAGE_SCOPE",
                child.getId(),
                "UPDATE",
                child.getBucket() + "/" + child.getPrefix());
        return Map.of("scope", views.scope(child), "instanceVersion", row.getVersion().toString());
    }

    @Transactional
    public Map<String, Object> writeState(long id, StorageConfigurationCommands.WriteState input) {
        long actor = access.actor();
        var row = configuration.lock(id);
        StorageRules.version(input.version(), row.getVersion());
        access.recheck(actor);
        configuration.busy(id);
        if (input.writeEnabled() && !writeProbeReady(row))
            throw BusinessException.error(ErrorCode.STORAGE_CHECK_REQUIRED)
                    .diagnosed("STORAGE_WRITE_PROBE_NOT_VERIFIED");
        var selected =
                defaults.selectOne(
                        new LambdaQueryWrapper<StorageDefault>()
                                .eq(StorageDefault::getId, 1L)
                                .last("FOR UPDATE"));
        if (!input.writeEnabled()
                && selected.getScopeId() != null
                && configuration.scopes(id).stream()
                        .anyMatch(s -> s.getId().equals(selected.getScopeId()))) {
            if (!input.clearDefault()) throw BusinessException.error(ErrorCode.CONFLICT);
            StorageRules.version(input.defaultVersion(), selected.getVersion());
            selected.setScopeId(null);
            selected.setVersion(selected.getVersion() + 1);
            defaults.updateById(selected);
        }
        configuration.auditConfiguration(
                "STORAGE_INSTANCE",
                id,
                input.writeEnabled() ? "ENABLE_WRITING" : "PAUSE_WRITING",
                row.getName());
        row.setWriteEnabled(input.writeEnabled());
        row.setVersion(row.getVersion() + 1);
        instances.updateById(row);
        return configuration.detail(id);
    }

    @Transactional
    public Map<String, Object> setDefault(StorageConfigurationCommands.DefaultTarget input) {
        long actor = access.actor();
        StorageScope selectedScope =
                input.scopeId() == null ? null : configuration.scope(input.scopeId());
        StorageInstance selectedInstance =
                selectedScope == null ? null : configuration.lock(selectedScope.getInstanceId());
        var row =
                defaults.selectOne(
                        new LambdaQueryWrapper<StorageDefault>()
                                .eq(StorageDefault::getId, 1L)
                                .last("FOR UPDATE"));
        StorageRules.version(input.version(), row.getVersion());
        access.recheck(actor);
        if (selectedInstance != null) configuration.busy(selectedInstance.getId());
        if (input.scopeId() != null) {
            if (input.instanceVersion() == null || input.scopeVersion() == null)
                throw BusinessException.error(ErrorCode.PRECONDITION_REQUIRED);
            selectedScope = configuration.scope(input.scopeId());
            StorageRules.version(input.instanceVersion(), selectedInstance.getVersion());
            StorageRules.version(input.scopeVersion(), selectedScope.getVersion());
            if (!Boolean.TRUE.equals(selectedInstance.getWriteEnabled())
                    || !writeProbeReady(selectedInstance, selectedScope))
                throw BusinessException.error(ErrorCode.STORAGE_CHECK_REQUIRED)
                        .diagnosed("STORAGE_WRITE_PROBE_NOT_VERIFIED");
            row.setScopeId(selectedScope.getId());
        } else row.setScopeId(null);
        row.setVersion(row.getVersion() + 1);
        defaults.updateById(row);
        configuration.auditConfiguration(
                "STORAGE_DEFAULT", 1L, input.scopeId() == null ? "CLEAR" : "SET", "全局默认位置");
        return views.defaultTarget(row);
    }

    @Transactional
    public void removeScope(long id, long version) {
        long actor = access.actor();
        var parent = configuration.lock(configuration.scope(id).getInstanceId());
        var child = configuration.scope(id);
        StorageRules.version(version, child.getVersion());
        configuration.busy(parent.getId());
        access.recheck(actor);
        var observation = json.read(child.getObservation());
        boolean freshEmpty =
                observation.path("confirmedEmpty").asBoolean()
                        && observation
                                .path("connectionFingerprint")
                                .asText()
                                .equals(secrets.fingerprint(parent))
                        && observation
                                .path("scopeVersion")
                                .asText()
                                .equals(child.getVersion().toString())
                        && observation.path("checkedAt").asLong() + 600
                                > Instant.now().getEpochSecond();
        if (Boolean.TRUE.equals(parent.getWriteEnabled())
                || id == Optional.ofNullable(configuration.defaultRow().getScopeId()).orElse(-1L)
                || rules.selectCount(
                                new LambdaQueryWrapper<StorageCleanupRule>()
                                        .eq(StorageCleanupRule::getScopeId, id))
                        > 0
                || !freshEmpty) throw BusinessException.error(ErrorCode.CONFLICT);
        configuration.auditConfiguration(
                "STORAGE_SCOPE", id, "REMOVE", child.getBucket() + "/" + child.getPrefix());
        scopes.deleteById(id);
        parent.setVersion(parent.getVersion() + 1);
        instances.updateById(parent);
    }

    private boolean writeProbeReady(StorageInstance instance) {
        return configuration.scopes(instance.getId()).stream()
                .anyMatch(scope -> writeProbeReady(instance, scope));
    }

    private boolean writeProbeReady(StorageInstance instance, StorageScope scope) {
        var observation = json.read(scope.getObservation());
        return "ACCESSIBLE".equals(observation.path("status").asText())
                && "PASSED".equals(observation.path("writeCheckStatus").asText())
                && secrets.fingerprint(instance)
                        .equals(observation.path("connectionFingerprint").asText())
                && scope.getVersion().toString().equals(observation.path("scopeVersion").asText())
                && observation.path("checkedAt").asLong() + 600 > Instant.now().getEpochSecond();
    }
}
