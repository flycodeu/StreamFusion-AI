package com.streamfusion.platform.storage.objects.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.baomidou.mybatisplus.core.toolkit.IdWorker;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.streamfusion.platform.common.exception.BusinessException;
import com.streamfusion.platform.common.exception.ErrorCode;
import com.streamfusion.platform.common.util.PlatformTime;
import com.streamfusion.platform.storage.configuration.entity.StorageInstance;
import com.streamfusion.platform.storage.configuration.entity.StorageScope;
import com.streamfusion.platform.storage.configuration.mapper.StorageInstanceMapper;
import com.streamfusion.platform.storage.configuration.mapper.StorageScopeMapper;
import com.streamfusion.platform.storage.configuration.service.StorageConfigurationService;
import com.streamfusion.platform.storage.maintenance.entity.StorageCleanupItem;
import com.streamfusion.platform.storage.maintenance.entity.StorageCleanupPlan;
import com.streamfusion.platform.storage.maintenance.mapper.StorageCleanupItemMapper;
import com.streamfusion.platform.storage.maintenance.mapper.StorageCleanupPlanMapper;
import com.streamfusion.platform.storage.objects.model.StorageObjectCommands;
import com.streamfusion.platform.storage.s3.StorageRemoteException;
import com.streamfusion.platform.storage.s3.StorageS3Client;
import com.streamfusion.platform.storage.support.StorageAccess;
import com.streamfusion.platform.storage.support.StorageJson;
import com.streamfusion.platform.storage.support.StorageRules;
import com.streamfusion.platform.storage.support.StorageTokens;
import com.streamfusion.platform.storage.tasks.entity.StorageTask;
import com.streamfusion.platform.storage.tasks.service.StorageTaskService;
import com.streamfusion.platform.storage.tasks.vo.StorageTaskViews;
import com.streamfusion.platform.storage.web.StoragePlanExecution;
import java.time.LocalDateTime;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Manual folder deletion plan lifecycle (preview, confirmation, execution, failure recording); S3
 * snapshot scanning and conditional deletion live in {@link StorageFolderSnapshotScanner}.
 */
@Service
@RequiredArgsConstructor
public class StorageFolderService {
    private final StorageConfigurationService configuration;
    private final StorageTaskService tasks;
    private final StorageFolderSnapshotScanner scanner;
    private final StorageCleanupPlanMapper plans;
    private final StorageCleanupItemMapper items;
    private final StorageInstanceMapper instances;
    private final StorageScopeMapper scopes;
    private final StorageAccess access;
    private final StorageTokens tokens;
    private final StorageJson json;
    private final StorageTaskViews views;

    @Transactional
    public Map<String, Object> preview(long scopeId, StorageObjectCommands.FolderDeletion input) {
        var instance = configuration.lock(configuration.scope(scopeId).getInstanceId());
        var scope = configuration.scope(scopeId);
        access.recheck(access.actor());
        StorageRules.version(input.instanceVersion(), instance.getVersion());
        StorageRules.version(input.scopeVersion(), scope.getVersion());
        String relative = StorageRules.prefix(input.prefix());
        if (relative.isEmpty() || relative.contains("\\")) throw StorageRules.invalid();
        for (String part : relative.substring(0, relative.length() - 1).split("/", -1))
            if (part.isEmpty() || part.equals(".") || part.equals(".."))
                throw StorageRules.invalid();
        String prefix = scope.getPrefix() + relative;
        StorageRules.contains(scope.getPrefix(), prefix);
        var task =
                tasks.enqueue(
                        instance.getId(),
                        "FOLDER_PREVIEW",
                        instance.getVersion(),
                        input.idempotencyKey(),
                        access.actor(),
                        Map.of(
                                "scopeId",
                                Long.toString(scopeId),
                                "prefix",
                                prefix,
                                "scopeVersion",
                                scope.getVersion()),
                        true);
        if (plans.selectById(task.getId()) == null) {
            var plan = new StorageCleanupPlan();
            plan.setId(task.getId());
            plan.setInstanceId(instance.getId());
            plan.setScopeId(scopeId);
            plan.setActorId(access.actor());
            plan.setInstanceVersion(instance.getVersion());
            plan.setScopeVersion(scope.getVersion());
            plan.setMode("MANUAL_FOLDER");
            plan.setInputJson(json.write(Map.of("prefix", prefix)));
            plan.setStatus("SCANNING");
            plan.setCandidateCount(0L);
            plan.setCandidateBytes(0L);
            plan.setLimitReached(false);
            plan.setVersion(0L);
            plan.setCreatedAt(StorageRules.now());
            plan.setExpiresAt(StorageRules.now().plusMinutes(10));
            plans.insert(plan);
        }
        return Map.of("taskId", task.getId().toString(), "planId", task.getId().toString());
    }

    public Map<String, Object> detail(long id) {
        var plan = require(id);
        if (plan.getActorId() != access.actor()) throw BusinessException.error(ErrorCode.FORBIDDEN);
        var result = new LinkedHashMap<String, Object>();
        result.put("planId", Long.toString(id));
        result.put("version", plan.getVersion().toString());
        result.put("prefix", prefix(plan));
        result.put("status", plan.getStatus());
        result.put("candidateCount", plan.getCandidateCount().toString());
        result.put("candidateBytes", plan.getCandidateBytes().toString());
        result.put("expiresAt", plan.getExpiresAt());
        if (plan.getExecutionTaskId() != null)
            result.put("execution", tasks.detail(plan.getExecutionTaskId()));
        if ("READY".equals(plan.getStatus()) && fresh(plan))
            result.put(
                    "confirmationToken",
                    tokens.create(
                            "FOLDER",
                            access.actor(),
                            Map.of(
                                    "planId",
                                    Long.toString(id),
                                    "version",
                                    plan.getVersion().toString()),
                            600));
        return result;
    }

    @Transactional
    public Map<String, Object> execute(long id, StoragePlanExecution input) {
        configuration.lock(require(id).getInstanceId());
        var plan = require(id);
        access.recheck(access.actor());
        StorageRules.version(input.planVersion(), plan.getVersion());
        if (plan.getActorId() != access.actor()) throw BusinessException.error(ErrorCode.FORBIDDEN);
        if (plan.getExecutionTaskId() != null) {
            var previous = tasks.require(plan.getExecutionTaskId());
            if (!previous.getRequestKey().equals(StorageRules.requestKey(input.idempotencyKey())))
                throw BusinessException.error(ErrorCode.CONFLICT);
            return views.task(previous);
        }
        var token = tokens.read(input.confirmationToken(), "FOLDER", access.actor());
        if (!"READY".equals(plan.getStatus())
                || !fresh(plan)
                || !token.path("planId").asText().equals(Long.toString(id))
                || !token.path("version").asText().equals(plan.getVersion().toString()))
            throw BusinessException.error(ErrorCode.STORAGE_PLAN_STALE);
        var task =
                tasks.enqueue(
                        plan.getInstanceId(),
                        "FOLDER_DELETE",
                        plan.getInstanceVersion(),
                        input.idempotencyKey(),
                        access.actor(),
                        Map.of("planId", Long.toString(id)),
                        true);
        plan.setExecutionTaskId(task.getId());
        plan.setStatus("QUEUED");
        plans.updateById(plan);
        configuration.auditConfiguration(
                "STORAGE_OBJECT", plan.getScopeId(), "FOLDER_DELETE", prefix(plan));
        return views.task(task);
    }

    public void build(StorageTask task) {
        var plan = require(task.getId());
        var instance = configuration.require(plan.getInstanceId());
        var scope = configuration.scope(plan.getScopeId());
        scanner.requireSupportedProtection(instance, scope);
        var snapshot = scanner.snapshot(task, instance, scope, prefix(plan));
        items.delete(
                new LambdaQueryWrapper<StorageCleanupItem>()
                        .eq(StorageCleanupItem::getPlanId, plan.getId()));
        for (var object : snapshot.values()) {
            var row = new StorageCleanupItem();
            row.setId(IdWorker.getId());
            row.setPlanId(plan.getId());
            row.setObjectKey(object.key());
            row.setEtag(object.etag());
            row.setSizeBytes(object.size());
            row.setLastModified(LocalDateTime.ofInstant(object.lastModified(), PlatformTime.ZONE));
            row.setStatus("NOT_SENT");
            items.insert(row);
        }
        tasks.validate(task);
        plan.setCandidateCount((long) snapshot.size());
        plan.setCandidateBytes(
                snapshot.values().stream().mapToLong(StorageS3Client.ObjectInfo::size).sum());
        plan.setStatus("READY");
        plan.setVersion(plan.getVersion() + 1);
        plan.setExpiresAt(StorageRules.now().plusMinutes(10));
        plans.updateById(plan);
        tasks.finish(
                task,
                "SUCCEEDED",
                Map.of("planId", plan.getId().toString(), "objects", snapshot.size()));
    }

    public void delete(StorageTask task) {
        var plan = require(json.read(task.getInputJson()).path("payload").path("planId").asLong());
        if (!Objects.equals(plan.getExecutionTaskId(), task.getId()) || !fresh(plan))
            throw BusinessException.error(ErrorCode.STORAGE_PLAN_STALE);
        var instance = configuration.require(plan.getInstanceId());
        var scope = configuration.scope(plan.getScopeId());
        scanner.requireSupportedProtection(instance, scope);
        var candidates =
                items.selectList(
                        new LambdaQueryWrapper<StorageCleanupItem>()
                                .eq(StorageCleanupItem::getPlanId, plan.getId())
                                .orderByAsc(StorageCleanupItem::getId));
        String folderPrefix = prefix(plan);
        var current = scanner.snapshot(task, instance, scope, folderPrefix);
        if (current.size() != candidates.size()
                || candidates.stream()
                        .anyMatch(row -> !scanner.same(row, current.get(row.getObjectKey()), true)))
            throw new StorageRemoteException("STORAGE_FOLDER_CHANGED", 409);
        // Files first, then deepest markers. New arrivals are never added to this immutable
        // selection.
        candidates.sort(
                Comparator.comparing((StorageCleanupItem row) -> row.getObjectKey().endsWith("/"))
                        .thenComparing(
                                Comparator.comparingInt(
                                                (StorageCleanupItem row) ->
                                                        row.getObjectKey().length())
                                        .reversed()));
        invalidateSnapshots(instance, scope);
        int deleted = scanner.deleteCandidates(task, instance, scope, folderPrefix, candidates);
        String state =
                scanner.isFolderEmpty(instance, scope, folderPrefix) ? "SUCCEEDED" : "PARTIAL";
        plan.setStatus(state);
        plans.updateById(plan);
        tasks.finish(
                task,
                state,
                Map.of(
                        "deleted",
                        deleted,
                        "total",
                        candidates.size(),
                        "prefix",
                        folderPrefix,
                        "reasonCode",
                        state.equals("SUCCEEDED")
                                ? "STORAGE_FOLDER_DELETED"
                                : "STORAGE_FOLDER_CHANGED"));
    }

    public void failed(StorageTask task, RuntimeException error) {
        long id =
                task.getType().equals("FOLDER_PREVIEW")
                        ? task.getId()
                        : json.read(task.getInputJson()).path("payload").path("planId").asLong();
        var plan = plans.selectById(id);
        if (plan == null) return;
        String reason =
                error instanceof StorageRemoteException remote
                        ? remote.reason()
                        : error instanceof BusinessException business
                                ? business.code().name()
                                : "STORAGE_FOLDER_FAILED";
        long deleted =
                items.selectCount(
                        new LambdaQueryWrapper<StorageCleanupItem>()
                                .eq(StorageCleanupItem::getPlanId, id)
                                .eq(StorageCleanupItem::getStatus, "DELETED"));
        boolean sent =
                items.selectCount(
                                new LambdaQueryWrapper<StorageCleanupItem>()
                                        .eq(StorageCleanupItem::getPlanId, id)
                                        .eq(StorageCleanupItem::getStatus, "SENDING"))
                        > 0;
        String state =
                sent
                        ? "UNKNOWN"
                        : deleted > 0
                                ? "PARTIAL"
                                : reason.equals("CANCELLED") ? "CANCELLED" : "FAILED";
        plan.setStatus(state);
        plans.updateById(plan);
        tasks.finish(
                task,
                state,
                Map.of(
                        "reasonCode",
                        reason,
                        "deleted",
                        deleted,
                        "total",
                        plan.getCandidateCount(),
                        "prefix",
                        prefix(plan),
                        "suggestion",
                        "刷新目录并查看删除记录；未处理及结果不明的项目不会自动重试"));
    }

    private void invalidateSnapshots(StorageInstance instance, StorageScope scope) {
        scopes.update(
                null,
                new LambdaUpdateWrapper<StorageScope>()
                        .eq(StorageScope::getId, scope.getId())
                        .set(StorageScope::getObservation, null));
        var usage = json.read(instance.getUsageSnapshot());
        if (usage.isObject()) {
            ((ObjectNode) usage).put("stale", true);
            instances.update(
                    null,
                    new LambdaUpdateWrapper<StorageInstance>()
                            .eq(StorageInstance::getId, instance.getId())
                            .set(StorageInstance::getUsageSnapshot, json.write(usage)));
        }
    }

    private StorageCleanupPlan require(long id) {
        var plan = plans.selectById(id);
        if (plan == null || !"MANUAL_FOLDER".equals(plan.getMode()))
            throw BusinessException.error(ErrorCode.NOT_FOUND);
        return plan;
    }

    private boolean fresh(StorageCleanupPlan plan) {
        return plan.getExpiresAt().isAfter(StorageRules.now())
                && configuration
                        .require(plan.getInstanceId())
                        .getVersion()
                        .equals(plan.getInstanceVersion())
                && configuration
                        .scope(plan.getScopeId())
                        .getVersion()
                        .equals(plan.getScopeVersion());
    }

    private String prefix(StorageCleanupPlan plan) {
        return json.read(plan.getInputJson()).path("prefix").asText();
    }
}
