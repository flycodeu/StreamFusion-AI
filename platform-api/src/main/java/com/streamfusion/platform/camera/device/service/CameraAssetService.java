package com.streamfusion.platform.camera.device.service;

import static com.streamfusion.platform.camera.device.service.CameraAssetRules.invalid;
import static com.streamfusion.platform.camera.device.service.CameraAssetRules.requireVersion;
import static com.streamfusion.platform.camera.device.service.CameraAssetRules.requireVersionWrite;
import static com.streamfusion.platform.camera.device.service.CameraAssetRules.requireWrite;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.streamfusion.platform.audit.pojo.dto.AuditContextDto;
import com.streamfusion.platform.camera.device.dto.CameraCreateDto;
import com.streamfusion.platform.camera.device.dto.CameraDeviceChannelCreateDto;
import com.streamfusion.platform.camera.device.dto.CameraDeviceCreateDto;
import com.streamfusion.platform.camera.device.dto.CameraDeviceUpdateDto;
import com.streamfusion.platform.camera.device.dto.CameraInitialProfileDto;
import com.streamfusion.platform.camera.device.dto.CameraProfileCreateDto;
import com.streamfusion.platform.camera.device.dto.CameraProfileUpdateDto;
import com.streamfusion.platform.camera.device.dto.CameraQueryDto;
import com.streamfusion.platform.camera.device.dto.CameraUpdateDto;
import com.streamfusion.platform.camera.device.entity.CameraChannelEntity;
import com.streamfusion.platform.camera.device.entity.CameraDeviceEntity;
import com.streamfusion.platform.camera.device.entity.CameraProfileEntity;
import com.streamfusion.platform.camera.device.mapper.CameraChannelMapper;
import com.streamfusion.platform.camera.device.mapper.CameraDeviceMapper;
import com.streamfusion.platform.camera.device.vo.CameraDeviceGroupVo;
import com.streamfusion.platform.camera.device.vo.CameraDeviceVo;
import com.streamfusion.platform.camera.device.vo.CameraProfileVo;
import com.streamfusion.platform.camera.device.vo.CameraVo;
import com.streamfusion.platform.camera.group.CameraGroupService;
import com.streamfusion.platform.camera.scope.CameraAccessService;
import com.streamfusion.platform.camera.scope.CameraAccessService.Actor;
import com.streamfusion.platform.camera.scope.mapper.CameraScopeMapper;
import com.streamfusion.platform.camera.source.CameraSourceQueries;
import com.streamfusion.platform.camera.source.CameraSourceService;
import com.streamfusion.platform.camera.source.mapper.CameraSourceBindingMapper;
import com.streamfusion.platform.common.exception.BusinessException;
import com.streamfusion.platform.common.exception.ErrorCode;
import com.streamfusion.platform.common.exception.details.CameraReferenceDetails;
import com.streamfusion.platform.common.pojo.vo.PageResultVo;
import com.streamfusion.platform.common.util.PlatformTime;
import com.streamfusion.platform.common.validation.DecimalInput;
import com.streamfusion.platform.common.validation.VersionCounter;
import java.time.Clock;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

/** Local assets only. Saving these records never discovers devices or starts media. */
@Service
@RequiredArgsConstructor
public class CameraAssetService {
    private final CameraChannelMapper channels;
    private final CameraDeviceMapper devices;
    private final CameraScopeMapper scopes;
    private final CameraSourceBindingMapper bindings;
    private final CameraAccessService access;
    private final CameraSourceService sources;
    private final CameraSourceQueries sourceQueries;
    private final CameraCreateService creates;
    private final CameraGroupService groups;
    private final Clock clock;
    private final CameraAssetQueries queries;
    private final CameraAssetRelations relations;
    private final CameraAssetRemovalService removal;
    private final CameraProfileWriteService profileWrites;
    private final CameraAssetAudit assetAudit;
    private final ApplicationEventPublisher events;

    public Map<String, Boolean> options() {
        boolean admin = access.readActor().superAdmin();
        return Map.of(
                "canManageShared",
                admin,
                "manualStorageReady",
                admin && sourceQueries.storageReady());
    }

    @Transactional(readOnly = true)
    public PageResultVo<CameraVo> page(CameraQueryDto query) {
        return queries.page(query);
    }

    @Transactional(readOnly = true)
    public PageResultVo<CameraDeviceGroupVo> devicePage(CameraQueryDto query) {
        return queries.devicePage(query);
    }

    @Transactional(readOnly = true)
    public PageResultVo<CameraVo> channelsOfDevice(String deviceId, CameraQueryDto query) {
        return queries.channelsOfDevice(deviceId, query);
    }

    @Transactional(readOnly = true)
    public CameraVo detail(String cameraId) {
        return queries.detail(cameraId);
    }

    @Transactional(readOnly = true)
    public List<CameraProfileVo> profiles(String cameraId) {
        return queries.profiles(cameraId);
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public Map<String, Object> create(CameraCreateDto input, AuditContextDto context) {
        Actor actor = access.lockActor();
        access.requireSuper(actor);
        var selection = validateChannel(input);
        return creates.execute(
                "CREATE_CAMERA",
                selection.sourceId(),
                input.getClientRequestId(),
                input,
                () -> {
                    var device =
                            insertDevice(
                                    input.getName(), "UNKNOWN", input.getRemark(), actor, context);
                    var channel = registerChannel(device, selection, input, actor, context);
                    channel.put("deviceId", device.getId().toString());
                    return channel;
                },
                result -> access.requireVisible(resultId(result, "cameraId"), actor));
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public Map<String, Object> createDevice(CameraDeviceCreateDto input, AuditContextDto context) {
        if (input == null) throw invalid("device");
        Actor actor = access.lockActor();
        access.requireSuper(actor);
        String name = CameraAssetRules.text(input.localName(), 128, "localName", false);
        String remark = CameraAssetRules.text(input.remark(), 500, "remark", true);
        String type = input.deviceType() == null ? "UNKNOWN" : input.deviceType();
        if (!Set.of("IPC", "NVR", "DVR", "ENCODER", "UNKNOWN").contains(type))
            throw invalid("deviceType");
        CameraCreateDto first = input.firstChannel();
        if (first != null && first.getClientRequestId() != null) throw invalid("firstChannel");
        ChannelSource selection = first == null ? null : validateChannel(first);
        var command = new CameraDeviceCreateDto(input.clientRequestId(), name, type, remark, first);
        return creates.execute(
                "CREATE_DEVICE",
                null,
                input.clientRequestId(),
                command,
                () -> {
                    var device = insertDevice(name, type, remark, actor, context);
                    Map<String, Object> result = new LinkedHashMap<>();
                    result.put("deviceId", device.getId().toString());
                    result.put("version", "0");
                    result.put("channelCount", first == null ? 0 : 1);
                    if (first != null) {
                        result.put(
                                "firstChannel",
                                deviceChannelReceipt(
                                        device.getId(),
                                        0L,
                                        registerChannel(device, selection, first, actor, context)));
                    }
                    return result;
                },
                result -> {
                    long id = resultId(result, "deviceId");
                    relations.device(id, false);
                    if (result.get("firstChannel") instanceof Map<?, ?> firstReceipt) {
                        long channelId =
                                DecimalInput.id(
                                        (String) firstReceipt.get("channelId"), "channelId");
                        requireOwnedChannel(id, channelId);
                    }
                });
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public Map<String, Object> addChannel(
            String deviceId, CameraDeviceChannelCreateDto input, AuditContextDto context) {
        Actor actor = access.lockActor();
        access.requireSuper(actor);
        long id = DecimalInput.id(deviceId, "deviceId");
        ChannelSource selection = validateChannel(input);
        long version = DecimalInput.version(input.getDeviceVersion(), "deviceVersion");
        return creates.execute(
                "ADD_CHANNEL",
                id,
                input.getClientRequestId(),
                input,
                () -> {
                    var device = relations.device(id, true);
                    requireVersion(device.getVersion(), version, false);
                    long next = VersionCounter.next(version);
                    var channel = registerChannel(device, selection, input, actor, context);
                    requireVersionWrite(
                            devices.update(
                                    null,
                                    new LambdaUpdateWrapper<CameraDeviceEntity>()
                                            .eq(CameraDeviceEntity::getId, id)
                                            .eq(CameraDeviceEntity::getVersion, version)
                                            .set(CameraDeviceEntity::getVersion, next)
                                            .set(CameraDeviceEntity::getUpdatedAt, now())
                                            .set(
                                                    CameraDeviceEntity::getUpdatedBy,
                                                    actor.userId())));
                    return deviceChannelReceipt(id, next, channel);
                },
                result -> {
                    relations.device(id, false);
                    requireOwnedChannel(id, resultId(result, "channelId"));
                });
    }

    private void requireOwnedChannel(long deviceId, long channelId) {
        var channel = channels.selectById(channelId);
        if (channel == null || !Objects.equals(channel.getDeviceId(), deviceId))
            throw BusinessException.error(ErrorCode.NOT_FOUND);
    }

    private CameraDeviceEntity insertDevice(
            String name, String type, String remark, Actor actor, AuditContextDto context) {
        var device = new CameraDeviceEntity();
        device.setLocalName(name);
        device.setDeviceType(type);
        device.setLifecycle("PENDING_ASSIGNMENT");
        device.setRemark(remark);
        device.setVersion(0L);
        device.setCreatedAt(now());
        device.setUpdatedAt(device.getCreatedAt());
        device.setCreatedBy(actor.userId());
        device.setUpdatedBy(actor.userId());
        requireWrite(devices.insert(device));
        assetAudit.deviceCreated(actor, device.getId(), name, context);
        return device;
    }

    private ChannelSource validateChannel(CameraCreateDto input) {
        if (input == null) throw invalid("camera");
        boolean inline = input.getConnection() != null;
        if (inline && (input.getSourceId() != null || input.getSourceVersion() != null))
            throw invalid("connection");
        Long sourceId = inline ? null : DecimalInput.id(input.getSourceId(), "sourceId");
        Long sourceVersion =
                inline ? null : DecimalInput.version(input.getSourceVersion(), "sourceVersion");
        input.setName(CameraAssetRules.text(input.getName(), 128, "name", false));
        input.setRemark(CameraAssetRules.text(input.getRemark(), 500, "remark", true));
        profileWrites.validateInitialProfiles(input);
        if (inline && !input.getProfiles().isEmpty()) throw invalid("profiles");
        return new ChannelSource(sourceId, sourceVersion);
    }

    private Map<String, Object> registerChannel(
            CameraDeviceEntity device,
            ChannelSource selection,
            CameraCreateDto input,
            Actor actor,
            AuditContextDto context) {
        var source =
                selection.sourceId() == null
                        ? sources.createManualDevice(
                                input.getConnection(), input.getName(), actor, context)
                        : sources.requireArchiveSource(
                                selection.sourceId(), selection.sourceVersion());
        return createChannel(device, source.getId(), source.getVersion(), input, actor, context);
    }

    private static Map<String, Object> deviceChannelReceipt(
            long deviceId, long deviceVersion, Map<String, Object> channel) {
        channel.put("deviceId", Long.toString(deviceId));
        channel.put("deviceVersion", Long.toString(deviceVersion));
        channel.put("channelId", channel.remove("cameraId"));
        return channel;
    }

    private record ChannelSource(Long sourceId, Long sourceVersion) {}

    private Map<String, Object> createChannel(
            CameraDeviceEntity device,
            long sourceId,
            long sourceVersion,
            CameraCreateDto input,
            Actor actor,
            AuditContextDto context) {
        var source = sources.requireArchiveSource(sourceId, sourceVersion);
        if (!input.getProfiles().isEmpty()) sources.requireManualSource(sourceId, sourceVersion);
        LocalDateTime now = now();
        CameraChannelEntity camera = new CameraChannelEntity();
        long deviceId = device.getId();
        camera.setSourceId(sourceId);
        camera.setDeviceId(deviceId);
        camera.setName(input.getName());
        camera.setRemark(input.getRemark());
        camera.setLifecycle(device.getLifecycle());
        camera.setMappingOrigin("MANUAL");
        camera.setVersion(0L);
        camera.setCreatedAt(now);
        camera.setUpdatedAt(now);
        camera.setCreatedBy(actor.userId());
        camera.setUpdatedBy(actor.userId());
        requireWrite(channels.insert(camera));
        String deviceKey = "manual:" + deviceId;
        if (bindings.deviceId(sourceId, deviceKey) == null)
            requireWrite(bindings.bindDevice(sourceId, deviceKey, deviceId));
        requireWrite(bindings.bindChannel(sourceId, "manual:" + UUID.randomUUID(), camera.getId()));
        List<Map<String, Object>> created = new ArrayList<>();
        Long defaultProfileId = null;
        for (CameraInitialProfileDto item : input.getProfiles()) {
            CameraProfileEntity profile =
                    profileWrites.insertProfile(
                            camera,
                            item.getLabel(),
                            item.getUsageHint(),
                            item.getEnabled(),
                            item.getLocator(),
                            actor);
            created.add(
                    Map.of(
                            "clientKey",
                            item.getClientKey(),
                            "streamProfileId",
                            profile.getId().toString(),
                            "version",
                            "0"));
            if (Objects.equals(item.getClientKey(), input.getDefaultProfileClientKey()))
                defaultProfileId = profile.getId();
        }
        if (defaultProfileId != null) {
            // The first value is part of creation, so the externally returned version remains zero.
            requireWrite(
                    channels.update(
                            null,
                            new LambdaUpdateWrapper<CameraChannelEntity>()
                                    .eq(CameraChannelEntity::getId, camera.getId())
                                    .set(
                                            CameraChannelEntity::getDefaultPreviewProfileId,
                                            defaultProfileId)));
        }
        assetAudit.channelCreated(actor, camera, context);
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("cameraId", camera.getId().toString());
        result.put("sourceId", source.getId().toString());
        result.put("sourceVersion", source.getVersion().toString());
        result.put("version", "0");
        result.put("lifecycle", camera.getLifecycle());
        result.put("defaultPreviewProfileId", Objects.toString(defaultProfileId, null));
        result.put("profiles", created);
        return result;
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public CameraVo update(String cameraId, CameraUpdateDto input, AuditContextDto context) {
        if (input == null) throw invalid("camera");
        Actor actor = access.lockActor();
        long id = DecimalInput.id(cameraId, "cameraId");
        CameraChannelEntity camera = relations.lockedChannel(id, actor);
        long version = DecimalInput.version(input.getVersion(), "version");
        requireVersion(camera.getVersion(), version, false);
        if (!actor.superAdmin()
                && (input.isLifecycleProvided()
                        || input.isConfirmationProvided()
                        || input.getRecordingAllowed() != null)) {
            throw BusinessException.error(ErrorCode.FORBIDDEN);
        }
        String name =
                input.isNameProvided()
                        ? CameraAssetRules.text(input.getName(), 128, "name", false)
                        : camera.getName();
        String remark =
                input.isRemarkProvided()
                        ? CameraAssetRules.text(input.getRemark(), 500, "remark", true)
                        : camera.getRemark();
        Long defaultId =
                input.isDefaultPreviewProfileIdProvided()
                        ? optionalId(input.getDefaultPreviewProfileId(), "defaultPreviewProfileId")
                        : camera.getDefaultPreviewProfileId();
        String lifecycle =
                input.isLifecycleProvided() ? input.getLifecycle() : camera.getLifecycle();
        if (input.isLifecycleProvided()
                && (lifecycle == null || !CameraAssetRules.LIFECYCLES.contains(lifecycle)))
            throw invalid("lifecycle");
        if (input.isDefaultPreviewProfileIdProvided() && defaultId != null)
            relations.validateDefault(id, defaultId, null);
        if (!Objects.equals(lifecycle, camera.getLifecycle())) {
            groups.verifyChannelLifecycle(actor, id, version, lifecycle, input.getConfirmation());
        }
        boolean recording =
                input.getRecordingAllowed() == null
                        ? Boolean.TRUE.equals(camera.getRecordingAllowed())
                        : input.getRecordingAllowed();
        if (recording == Boolean.TRUE.equals(camera.getRecordingAllowed())
                && Objects.equals(name, camera.getName())
                && Objects.equals(remark, camera.getRemark())
                && Objects.equals(defaultId, camera.getDefaultPreviewProfileId())
                && Objects.equals(lifecycle, camera.getLifecycle()))
            return queries.detail(id, actor);
        VersionCounter.requireIncrementable(version);
        var changedAt = PlatformTime.nowMicros(clock);
        requireVersionWrite(
                channels.update(
                        null,
                        new LambdaUpdateWrapper<CameraChannelEntity>()
                                .eq(CameraChannelEntity::getId, id)
                                .eq(CameraChannelEntity::getVersion, version)
                                .set(CameraChannelEntity::getName, name)
                                .set(CameraChannelEntity::getRemark, remark)
                                .set(CameraChannelEntity::getRecordingAllowed, recording)
                                .set(CameraChannelEntity::getDefaultPreviewProfileId, defaultId)
                                .set(CameraChannelEntity::getLifecycle, lifecycle)
                                .setIncrBy(CameraChannelEntity::getVersion, 1)
                                .set(CameraChannelEntity::getUpdatedAt, changedAt)
                                .set(CameraChannelEntity::getUpdatedBy, actor.userId())));
        if (!recording && Boolean.TRUE.equals(camera.getRecordingAllowed()))
            events.publishEvent(new CameraRecordingRevoked(id, changedAt));
        assetAudit.channelUpdated(
                actor, camera, name, lifecycle, defaultId, recording, version + 1, context);
        return queries.detail(id, actor);
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public void delete(String cameraId, String requestedVersion, AuditContextDto context) {
        Actor actor = access.lockActor();
        access.requireSuper(actor);
        long id = DecimalInput.id(cameraId, "cameraId");
        CameraChannelEntity camera = relations.lockedChannel(id, actor);
        requireVersion(
                camera.getVersion(), DecimalInput.version(requestedVersion, "version"), true);
        removal.deleteChannel(camera, actor, context);
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public Map<String, Object> addProfile(
            String cameraId, CameraProfileCreateDto input, AuditContextDto context) {
        return profileWrites.addProfile(cameraId, input, context);
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public CameraProfileVo updateProfile(
            String cameraId,
            String profileId,
            CameraProfileUpdateDto input,
            AuditContextDto context) {
        return profileWrites.updateProfile(cameraId, profileId, input, context);
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public void deleteProfile(
            String cameraId, String profileId, String requestedVersion, AuditContextDto context) {
        profileWrites.deleteProfile(cameraId, profileId, requestedVersion, context);
    }

    @Transactional(readOnly = true)
    public CameraDeviceVo device(String deviceId) {
        return queries.device(deviceId);
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public CameraDeviceVo updateDevice(
            String deviceId, CameraDeviceUpdateDto input, AuditContextDto context) {
        if (input == null) throw invalid("device");
        Actor actor = access.lockActor();
        access.requireSuper(actor);
        long id = DecimalInput.id(deviceId, "deviceId");
        var device = relations.device(id, true);
        long version = DecimalInput.version(input.getVersion(), "version");
        requireVersion(device.getVersion(), version, false);
        String name =
                input.isLocalNameProvided()
                        ? CameraAssetRules.text(input.getLocalName(), 128, "localName", true)
                        : device.getLocalName();
        String remark =
                input.isRemarkProvided()
                        ? CameraAssetRules.text(input.getRemark(), 500, "remark", true)
                        : device.getRemark();
        if (Objects.equals(name, device.getLocalName())
                && Objects.equals(remark, device.getRemark())) return queries.deviceView(device);
        VersionCounter.requireIncrementable(version);
        requireVersionWrite(
                devices.update(
                        null,
                        new LambdaUpdateWrapper<CameraDeviceEntity>()
                                .eq(CameraDeviceEntity::getId, id)
                                .eq(CameraDeviceEntity::getVersion, version)
                                .set(CameraDeviceEntity::getLocalName, name)
                                .set(CameraDeviceEntity::getRemark, remark)
                                .set(CameraDeviceEntity::getVersion, version + 1)
                                .set(CameraDeviceEntity::getUpdatedAt, now())
                                .set(CameraDeviceEntity::getUpdatedBy, actor.userId())));
        var result = queries.deviceView(relations.device(id, false));
        assetAudit.deviceUpdated(actor, device, result.name(), version + 1, context);
        return result;
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public void deleteDevice(String deviceId, String requestedVersion, AuditContextDto context) {
        Actor actor = access.lockActor();
        access.requireSuper(actor);
        long id = DecimalInput.id(deviceId, "deviceId");
        CameraDeviceEntity device = relations.device(id, true);
        requireVersion(
                device.getVersion(), DecimalInput.version(requestedVersion, "version"), true);
        long count =
                channels.selectCount(
                        new LambdaQueryWrapper<CameraChannelEntity>()
                                .eq(CameraChannelEntity::getDeviceId, id));
        if (count > 0) throw referenced("CAMERA_CHANNEL", count);
        long deviceGrants = scopes.deviceGrantCount(id);
        if (deviceGrants > 0) throw referenced("DIRECT_DEVICE_GRANT", deviceGrants);
        requireWrite(devices.deleteById(id));
        assetAudit.deviceDeleted(actor, device, context);
    }

    private static BusinessException referenced(String type, long count) {
        return BusinessException.error(
                ErrorCode.CAMERA_REFERENCED,
                new CameraReferenceDetails(
                        List.of(new CameraReferenceDetails.Reference(type, count))));
    }

    private static long resultId(Map<String, Object> result, String field) {
        return DecimalInput.id((String) result.get(field), field);
    }

    private static Long optionalId(String value, String field) {
        return value == null ? null : DecimalInput.id(value, field);
    }

    private LocalDateTime now() {
        return PlatformTime.now(clock);
    }
}
