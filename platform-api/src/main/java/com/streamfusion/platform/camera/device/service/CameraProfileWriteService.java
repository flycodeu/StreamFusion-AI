package com.streamfusion.platform.camera.device.service;

import static com.streamfusion.platform.camera.device.service.CameraAssetRules.*;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.streamfusion.platform.algorithm.task.service.TaskCameraReferences;
import com.streamfusion.platform.audit.pojo.dto.AuditContextDto;
import com.streamfusion.platform.audit.service.AuditService;
import com.streamfusion.platform.camera.device.dto.CameraCreateDto;
import com.streamfusion.platform.camera.device.dto.CameraInitialProfileDto;
import com.streamfusion.platform.camera.device.dto.CameraProfileCreateDto;
import com.streamfusion.platform.camera.device.dto.CameraProfileUpdateDto;
import com.streamfusion.platform.camera.device.entity.CameraChannelEntity;
import com.streamfusion.platform.camera.device.entity.CameraProfileEntity;
import com.streamfusion.platform.camera.device.mapper.CameraChannelMapper;
import com.streamfusion.platform.camera.device.mapper.CameraProfileMapper;
import com.streamfusion.platform.camera.device.vo.CameraProfileVo;
import com.streamfusion.platform.camera.locator.CameraLocatorService;
import com.streamfusion.platform.camera.locator.dto.CameraLocatorDto;
import com.streamfusion.platform.camera.scope.CameraAccessService;
import com.streamfusion.platform.camera.scope.CameraAccessService.Actor;
import com.streamfusion.platform.common.exception.BusinessException;
import com.streamfusion.platform.common.exception.ErrorCode;
import com.streamfusion.platform.common.exception.details.CameraReferenceDetails;
import com.streamfusion.platform.common.util.PlatformTime;
import com.streamfusion.platform.common.validation.DecimalInput;
import com.streamfusion.platform.common.validation.VersionCounter;
import java.time.Clock;
import java.time.LocalDateTime;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

/**
 * Owns manual stream-profile validation, creation, updates, default-preview replacement, and
 * deletion inside the caller's asset transaction.
 */
@Component
@RequiredArgsConstructor
class CameraProfileWriteService {
    private final CameraChannelMapper channels;
    private final CameraProfileMapper profiles;
    private final CameraAccessService access;
    private final CameraLocatorService locators;
    private final CameraCreateService creates;
    private final CameraAssetQueries queries;
    private final CameraAssetRelations relations;
    private final AuditService audit;
    private final CameraAssetAudit assetAudit;
    private final TaskCameraReferences taskReferences;
    private final Clock clock;

    void validateInitialProfiles(CameraCreateDto input) {
        if (input.getProfiles() == null) input.setProfiles(List.of());
        if (input.getProfiles().size() > 8) throw invalid("profiles");
        Set<String> keys = new HashSet<>();
        boolean defaultFound = input.getDefaultProfileClientKey() == null;
        for (CameraInitialProfileDto profile : input.getProfiles()) {
            if (profile == null) throw invalid("profiles");
            profile.setClientKey(
                    CameraAssetRules.text(profile.getClientKey(), 64, "clientKey", false));
            if (!keys.add(profile.getClientKey())) throw invalid("clientKey");
            profile.setLabel(CameraAssetRules.text(profile.getLabel(), 64, "label", false));
            CameraAssetRules.usage(profile.getUsageHint());
            CameraAssetRules.enabled(profile.getEnabled());
            CameraAssetRules.rtsp(profile.getLocatorKind());
            if (profile.getLocator() == null) throw invalid("locator");
            if (Objects.equals(profile.getClientKey(), input.getDefaultProfileClientKey())) {
                if (!profile.getEnabled()) throw invalid("defaultProfileClientKey");
                defaultFound = true;
            }
        }
        if (!defaultFound) throw invalid("defaultProfileClientKey");
    }

    CameraProfileEntity insertProfile(
            CameraChannelEntity camera,
            String label,
            String usage,
            boolean enabled,
            CameraLocatorDto locator,
            Actor actor) {
        CameraProfileEntity profile = new CameraProfileEntity();
        profile.setSourceId(camera.getSourceId());
        profile.setChannelId(camera.getId());
        profile.setExternalProfileKey("manual:" + UUID.randomUUID());
        profile.setLabel(label);
        profile.setUsageHint(usage);
        profile.setUsageOrigin("UNKNOWN".equals(usage) ? "UNKNOWN" : "MANUAL");
        profile.setEnabled(enabled);
        profile.setVersion(0L);
        profile.setCreatedAt(now());
        profile.setUpdatedAt(profile.getCreatedAt());
        profile.setCreatedBy(actor.userId());
        profile.setUpdatedBy(actor.userId());
        requireWrite(profiles.insert(profile));
        locators.create(
                camera.getSourceId(), profile.getId(), profile.getExternalProfileKey(), locator);
        return profile;
    }

    Map<String, Object> addProfile(
            String cameraId, CameraProfileCreateDto input, AuditContextDto context) {
        if (input == null) throw invalid("profile");
        Actor actor = access.lockActor();
        access.requireSuper(actor);
        long id = DecimalInput.id(cameraId, "cameraId");
        long version = DecimalInput.version(input.getCameraVersion(), "cameraVersion");
        input.setLabel(CameraAssetRules.text(input.getLabel(), 64, "label", false));
        CameraAssetRules.usage(input.getUsageHint());
        CameraAssetRules.enabled(input.getEnabled());
        CameraAssetRules.rtsp(input.getLocatorKind());
        if (input.getLocator() == null) throw invalid("locator");
        return creates.execute(
                "ADD_PROFILE",
                id,
                input.getClientRequestId(),
                input,
                () -> {
                    CameraChannelEntity camera = relations.lockedChannel(id, actor);
                    requireVersion(camera.getVersion(), version, false);
                    relations.requireManual(camera);
                    if (profiles.selectCount(
                                    new LambdaQueryWrapper<CameraProfileEntity>()
                                            .eq(CameraProfileEntity::getChannelId, id))
                            >= 32) throw invalid("profiles");
                    CameraProfileEntity profile =
                            insertProfile(
                                    camera,
                                    input.getLabel(),
                                    input.getUsageHint(),
                                    input.getEnabled(),
                                    input.getLocator(),
                                    actor);
                    record(
                            actor,
                            "CAMERA_PROFILE",
                            profile.getId(),
                            "CAMERA_PROFILE_CREATE",
                            profile.getLabel(),
                            context);
                    return Map.of(
                            "streamProfileId",
                            profile.getId().toString(),
                            "version",
                            "0",
                            "cameraId",
                            cameraId);
                },
                result -> {
                    access.requireVisible(id, actor);
                    relations.profile(
                            id,
                            DecimalInput.id(
                                    (String) result.get("streamProfileId"), "streamProfileId"),
                            false);
                });
    }

    CameraProfileVo updateProfile(
            String cameraId,
            String profileId,
            CameraProfileUpdateDto input,
            AuditContextDto context) {
        if (input == null) throw invalid("profile");
        Actor actor = access.lockActor();
        access.requireSuper(actor);
        long id = DecimalInput.id(cameraId, "cameraId");
        long pid = DecimalInput.id(profileId, "streamProfileId");
        CameraChannelEntity camera = relations.lockedChannel(id, actor);
        CameraProfileEntity profile = relations.profile(id, pid, true);
        long version = DecimalInput.version(input.getVersion(), "version");
        requireVersion(profile.getVersion(), version, false);
        String label =
                input.isLabelProvided()
                        ? CameraAssetRules.text(input.getLabel(), 64, "label", false)
                        : profile.getLabel();
        String usage =
                input.isUsageHintProvided()
                        ? CameraAssetRules.usage(input.getUsageHint())
                        : profile.getUsageHint();
        boolean enabled =
                input.isEnabledProvided()
                        ? CameraAssetRules.enabled(input.getEnabled())
                        : profile.getEnabled();
        if (input.isLocatorKindProvided()) {
            relations.requireManualSource(profile.getSourceId());
            CameraAssetRules.rtsp(input.getLocatorKind());
        }
        if (input.isLocatorProvided()) {
            if (input.getLocator() == null) throw invalid("locator");
            relations.requireManualSource(profile.getSourceId());
        }
        boolean clearingDefault =
                !enabled && Objects.equals(camera.getDefaultPreviewProfileId(), pid);
        if (clearingDefault) {
            if (!input.isReplacementDefaultProfileIdProvided())
                throw invalid("replacementDefaultProfileId");
            long cameraVersion = DecimalInput.version(input.getCameraVersion(), "cameraVersion");
            requireVersion(camera.getVersion(), cameraVersion, false);
            Long replacement =
                    input.getReplacementDefaultProfileId() == null
                            ? null
                            : DecimalInput.id(
                                    input.getReplacementDefaultProfileId(),
                                    "replacementDefaultProfileId");
            if (replacement != null) relations.validateDefault(id, replacement, pid);
            changeDefault(camera, replacement, actor, context);
        } else if (input.isReplacementDefaultProfileIdProvided()
                || input.getCameraVersion() != null) {
            throw invalid("replacementDefaultProfileId");
        }
        String usageOrigin = input.isUsageHintProvided() ? "MANUAL" : profile.getUsageOrigin();
        boolean changed =
                !Objects.equals(label, profile.getLabel())
                        || !Objects.equals(usage, profile.getUsageHint())
                        || !Objects.equals(usageOrigin, profile.getUsageOrigin())
                        || enabled != profile.getEnabled()
                        || input.isLocatorProvided();
        if (!changed) return queries.profileView(profile, actor);
        VersionCounter.requireIncrementable(version);
        if (input.isLocatorProvided())
            locators.update(
                    profile.getSourceId(),
                    pid,
                    profile.getExternalProfileKey(),
                    input.getLocator());
        requireVersionWrite(
                profiles.update(
                        null,
                        new LambdaUpdateWrapper<CameraProfileEntity>()
                                .eq(CameraProfileEntity::getId, pid)
                                .eq(CameraProfileEntity::getVersion, version)
                                .set(CameraProfileEntity::getLabel, label)
                                .set(CameraProfileEntity::getUsageHint, usage)
                                .set(CameraProfileEntity::getUsageOrigin, usageOrigin)
                                .set(CameraProfileEntity::getEnabled, enabled)
                                .setIncrBy(CameraProfileEntity::getVersion, 1)
                                .set(CameraProfileEntity::getUpdatedAt, now())
                                .set(CameraProfileEntity::getUpdatedBy, actor.userId())));
        audit.record(
                actor.userId(),
                "CAMERA_PROFILE",
                pid,
                "CAMERA_PROFILE_UPDATE",
                "SUCCESS",
                null,
                context,
                Map.of(
                        "name",
                        label,
                        "label",
                        label,
                        "usageHint",
                        usage,
                        "enabled",
                        Boolean.toString(enabled)));
        return queries.profileView(relations.profile(id, pid, false), actor);
    }

    void deleteProfile(
            String cameraId, String profileId, String requestedVersion, AuditContextDto context) {
        Actor actor = access.lockActor();
        access.requireSuper(actor);
        long id = DecimalInput.id(cameraId, "cameraId");
        long pid = DecimalInput.id(profileId, "streamProfileId");
        CameraChannelEntity camera = relations.lockedChannel(id, actor);
        CameraProfileEntity profile = relations.profile(id, pid, true);
        requireVersion(
                profile.getVersion(), DecimalInput.version(requestedVersion, "version"), true);
        if (Objects.equals(camera.getDefaultPreviewProfileId(), pid))
            throw BusinessException.error(
                    ErrorCode.CAMERA_REFERENCED,
                    new CameraReferenceDetails(
                            List.of(
                                    new CameraReferenceDetails.Reference(
                                            "DEFAULT_PREVIEW_PROFILE", 1))));
        taskReferences.requireRemovable(List.of(id), pid);
        locators.delete(pid);
        requireWrite(profiles.deleteById(pid));
        record(actor, "CAMERA_PROFILE", pid, "CAMERA_PROFILE_DELETE", profile.getLabel(), context);
    }

    private void record(
            Actor actor,
            String type,
            long id,
            String action,
            String name,
            AuditContextDto context) {
        Map<String, Object> summary = new LinkedHashMap<>();
        summary.put("name", name);
        audit.record(actor.userId(), type, id, action, "SUCCESS", null, context, summary);
    }

    private void changeDefault(
            CameraChannelEntity camera, Long replacement, Actor actor, AuditContextDto context) {
        VersionCounter.requireIncrementable(camera.getVersion());
        requireVersionWrite(
                channels.update(
                        null,
                        new LambdaUpdateWrapper<CameraChannelEntity>()
                                .eq(CameraChannelEntity::getId, camera.getId())
                                .eq(CameraChannelEntity::getVersion, camera.getVersion())
                                .set(CameraChannelEntity::getDefaultPreviewProfileId, replacement)
                                .setIncrBy(CameraChannelEntity::getVersion, 1)
                                .set(CameraChannelEntity::getUpdatedAt, now())
                                .set(CameraChannelEntity::getUpdatedBy, actor.userId())));
        assetAudit.channelUpdated(
                actor,
                camera,
                camera.getName(),
                camera.getLifecycle(),
                replacement,
                Boolean.TRUE.equals(camera.getRecordingAllowed()),
                camera.getVersion() + 1,
                context);
    }

    private LocalDateTime now() {
        return PlatformTime.now(clock);
    }
}
