package com.streamfusion.platform.camera.access.service;

import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.streamfusion.platform.camera.access.adapter.CameraAccessCatalog;
import com.streamfusion.platform.camera.access.adapter.CameraStreamProtocol;
import com.streamfusion.platform.camera.access.pojo.CameraConnection;
import com.streamfusion.platform.camera.access.pojo.CameraImportResult;
import com.streamfusion.platform.camera.access.pojo.ImportSelection;
import com.streamfusion.platform.camera.access.service.CameraAccessImportPlanner.Prepared;
import com.streamfusion.platform.camera.mapper.CameraChannelMapper;
import com.streamfusion.platform.camera.mapper.CameraDeviceGroupMapper;
import com.streamfusion.platform.camera.mapper.CameraDeviceMapper;
import com.streamfusion.platform.camera.mapper.CameraProfileMapper;
import com.streamfusion.platform.camera.mapper.CameraSourceBindingMapper;
import com.streamfusion.platform.camera.pojo.entity.CameraChannelEntity;
import com.streamfusion.platform.camera.pojo.entity.CameraDeviceEntity;
import com.streamfusion.platform.camera.pojo.entity.CameraProfileEntity;
import com.streamfusion.platform.camera.service.CameraAccessService.Actor;
import com.streamfusion.platform.camera.service.CameraGroupService;
import com.streamfusion.platform.camera.service.CameraLocatorService;
import com.streamfusion.platform.camera.service.CameraSourceRules;
import com.streamfusion.platform.camera.service.CameraSourceService;
import com.streamfusion.platform.common.exception.BusinessException;
import com.streamfusion.platform.common.exception.ErrorCode;
import com.streamfusion.platform.common.util.PlatformTime;
import com.streamfusion.platform.monitor.audit.pojo.dto.AuditContextDto;
import com.streamfusion.platform.monitor.audit.service.AuditService;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * Persists a selected catalogue in the caller's locked job transaction; never performs network IO.
 */
@Service
@RequiredArgsConstructor
public class CameraAccessImportService {
    private final CameraSourceService sources;
    private final CameraAccessImportPlanner planner;
    private final CameraLocatorService locators;
    private final CameraChannelMapper channels;
    private final CameraProfileMapper profiles;
    private final CameraSourceBindingMapper bindings;
    private final CameraDeviceGroupMapper memberships;
    private final CameraDeviceMapper devices;
    private final CameraGroupService groups;
    private final AuditService audit;
    private final Clock clock;

    public CameraConnection resolveConnection(CameraConnection input) {
        return sources.resolveConnection(input);
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public Map<String, Object> preview(
            long jobId,
            long version,
            CameraConnection connection,
            CameraAccessCatalog catalog,
            ImportSelection selection,
            Actor actor) {
        var prepared = planner.prepare(connection, catalog, selection, actor);
        var result =
                new LinkedHashMap<>(
                        groups.previewImport(
                                actor,
                                jobId,
                                version,
                                prepared.groupId(),
                                prepared.newCount(),
                                prepared.proof()));
        result.put("cameraCount", prepared.selected().size());
        result.put("unresolvedCount", prepared.unresolvedCount());
        return result;
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public Map<String, Object> execute(
            long jobId,
            long version,
            CameraConnection connection,
            CameraAccessCatalog catalog,
            ImportSelection selection,
            Actor actor,
            AuditContextDto context) {
        var prepared = planner.prepare(connection, catalog, selection, actor);
        groups.verifyImport(
                actor,
                jobId,
                version,
                prepared.groupId(),
                prepared.proof(),
                selection.confirmation());
        return persist(connection, catalog, selection, actor, context, prepared).toView();
    }

    /**
     * Only the fenced bulk worker calls this, after validating its persisted placement approval.
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public CameraImportResult executeBackground(
            CameraConnection connection,
            CameraAccessCatalog catalog,
            Long groupId,
            Actor actor,
            AuditContextDto context) {
        var selection = planner.bulkSelection(catalog, groupId);
        return persist(
                connection,
                catalog,
                selection,
                actor,
                context,
                planner.prepare(connection, catalog, selection, actor));
    }

    private CameraImportResult persist(
            CameraConnection connection,
            CameraAccessCatalog catalog,
            ImportSelection selection,
            Actor actor,
            AuditContextDto context,
            Prepared prepared) {
        if (prepared.unresolvedCount() > 0) throw invalid();
        var source = sources.createImported(connection, catalog.adapterType(), actor, context);
        LocalDateTime observedAt =
                catalog.observedAt() == null
                        ? null
                        : LocalDateTime.ofInstant(catalog.observedAt(), PlatformTime.ZONE)
                                .truncatedTo(ChronoUnit.MICROS);
        Map<String, Long> deviceIds = new LinkedHashMap<>();
        Set<Long> createdDevices = new HashSet<>();
        Set<Long> usedDevices = new HashSet<>();
        List<CameraImportResult.ImportedCamera> results = new ArrayList<>();
        int created = 0;
        for (var selected : prepared.selected()) {
            var observedDevice = catalog.deviceFor(selected.channel());
            if (observedDevice == null && CameraStreamProtocol.supports(catalog.adapterType())) {
                observedDevice =
                        new CameraAccessCatalog.Device(
                                selected.channel().externalKey(),
                                selected.channel().name(),
                                null,
                                null,
                                null,
                                null);
            }
            var observation = observedDevice;
            Long deviceId =
                    observation == null
                            ? prepared.targetDeviceId()
                            : deviceIds.computeIfAbsent(
                                    observation.externalKey(),
                                    ignored ->
                                            ensureDevice(
                                                    source.getId(),
                                                    observation,
                                                    prepared.targetDeviceId(),
                                                    prepared.groupId(),
                                                    createdDevices,
                                                    actor,
                                                    observedAt));
            if (observation == null && deviceId != null) {
                String ownerKey = "manual:" + deviceId;
                if (bindings.deviceId(source.getId(), ownerKey) == null)
                    bindings.bindDevice(source.getId(), ownerKey, deviceId);
            }
            var camera = prepared.existing().get(selected.channel().externalKey());
            boolean fresh = camera == null;
            if (fresh) {
                camera =
                        insertChannel(
                                source.getId(), deviceId, catalog, selected, observedAt, actor);
                created++;
            }
            boolean firstManualBinding =
                    !fresh
                            && selection.target() != null
                            && source.getId().equals(camera.getSourceId())
                            && "MANUAL".equals(camera.getMappingOrigin())
                            && camera.getDefaultPreviewProfileId() == null
                            && prepared.profiles()
                                    .getOrDefault(camera.getId(), List.of())
                                    .isEmpty();
            if (!fresh && selection.target() != null) {
                String key = bindings.channelKey(source.getId(), camera.getId());
                String external = selected.channel().externalKey();
                if (key == null) {
                    bindings.bindChannel(source.getId(), external, camera.getId());
                } else if (!key.equals(external)) {
                    if (!key.startsWith("manual:")
                            || !"MANUAL".equals(camera.getMappingOrigin())
                            || bindings.replaceChannelKey(
                                            source.getId(), camera.getId(), key, external)
                                    != 1) throw BusinessException.error(ErrorCode.CONFLICT);
                }
            } else if (!fresh
                    && !CameraStreamProtocol.supports(catalog.adapterType())
                    && newer(observedAt, camera.getCatalogObservedAt())) {
                refreshChannelObservation(camera, selected.channel(), observedAt);
            }
            Long defaultId =
                    syncProfiles(
                            source.getId(),
                            camera,
                            selected,
                            catalog.adapterType(),
                            connection,
                            prepared,
                            actor,
                            observedAt,
                            context);
            // Repeated discovery never overwrites any local settings of an existing
            // channel/profile.
            if ((fresh || firstManualBinding) && defaultId != null)
                channels.update(
                        null,
                        new LambdaUpdateWrapper<CameraChannelEntity>()
                                .eq(CameraChannelEntity::getId, camera.getId())
                                .set(CameraChannelEntity::getDefaultPreviewProfileId, defaultId));
            if (fresh) {
                audit.record(
                        actor.userId(),
                        "CAMERA",
                        camera.getId(),
                        "CAMERA_CREATE",
                        "SUCCESS",
                        null,
                        context,
                        Map.of("name", camera.getName()));
            }
            Long owner = deviceId == null ? camera.getDeviceId() : deviceId;
            if (owner != null) usedDevices.add(owner);
            results.add(
                    new CameraImportResult.ImportedCamera(
                            selected.index(),
                            owner,
                            camera.getId(),
                            camera.getVersion(),
                            fresh
                                    ? CameraImportResult.Status.CREATED
                                    : CameraImportResult.Status.EXISTING));
        }
        return new CameraImportResult(
                source.getId(),
                source.getVersion(),
                results,
                created,
                results.size() - created,
                createdDevices.size(),
                usedDevices.size() - createdDevices.size());
    }

    private CameraChannelEntity insertChannel(
            long sourceId,
            Long deviceId,
            CameraAccessCatalog catalog,
            CameraAccessImportPlanner.Selected selected,
            LocalDateTime observedAt,
            Actor actor) {
        var camera = new CameraChannelEntity();
        camera.setSourceId(sourceId);
        camera.setDeviceId(deviceId);
        camera.setName(display(selected.channel().name(), 128, "相机 " + (selected.index() + 1)));
        camera.setSourceName(optionalText(selected.channel().name(), 128));
        camera.setLifecycle(devices.selectById(deviceId).getLifecycle());
        camera.setMappingOrigin(
                CameraStreamProtocol.supports(catalog.adapterType()) ? "MANUAL" : "ADAPTER");
        camera.setCatalogObservedAt(
                CameraStreamProtocol.supports(catalog.adapterType()) ? null : observedAt);
        camera.setVersion(0L);
        camera.setCreatedAt(now());
        camera.setUpdatedAt(camera.getCreatedAt());
        camera.setCreatedBy(actor.userId());
        camera.setUpdatedBy(actor.userId());
        channels.insert(camera);
        bindings.bindChannel(sourceId, selected.channel().externalKey(), camera.getId());
        return camera;
    }

    private void refreshChannelObservation(
            CameraChannelEntity camera,
            CameraAccessCatalog.Channel channel,
            LocalDateTime observedAt) {
        var update =
                new LambdaUpdateWrapper<CameraChannelEntity>()
                        .eq(CameraChannelEntity::getId, camera.getId())
                        .eq(CameraChannelEntity::getVersion, camera.getVersion())
                        .and(
                                q ->
                                        q.isNull(CameraChannelEntity::getCatalogObservedAt)
                                                .or()
                                                .lt(
                                                        CameraChannelEntity::getCatalogObservedAt,
                                                        observedAt))
                        .set(
                                CameraChannelEntity::getSourceName,
                                observedText(channel.name(), 128, camera.getSourceName()))
                        .set(CameraChannelEntity::getCatalogObservedAt, observedAt);
        if (channels.update(null, update) != 1)
            throw BusinessException.error(ErrorCode.VERSION_CONFLICT);
    }

    private Long syncProfiles(
            long sourceId,
            CameraChannelEntity camera,
            CameraAccessImportPlanner.Selected selected,
            String adapterType,
            CameraConnection connection,
            Prepared prepared,
            Actor actor,
            LocalDateTime observedAt,
            AuditContextDto context) {
        Map<String, CameraProfileEntity> known = new HashMap<>();
        for (var profile : prepared.profiles().getOrDefault(camera.getId(), List.of()))
            if (profile.getSourceId() == sourceId)
                known.put(profile.getExternalProfileKey(), profile);
        Long defaultId = null;
        for (int index : selected.profileIndexes()) {
            var item = selected.channel().profiles().get(index);
            var profile = known.get(item.externalKey());
            if (profile == null) {
                profile =
                        insertProfile(
                                sourceId, camera.getId(), item, adapterType, actor, observedAt);
                locators.createImported(
                        sourceId,
                        profile.getId(),
                        selected.channel().externalKey(),
                        item.externalKey(),
                        item.locator(),
                        connection.rtspPort() == null ? 554 : connection.rtspPort());
                audit.record(
                        actor.userId(),
                        "CAMERA_PROFILE",
                        profile.getId(),
                        "CAMERA_PROFILE_CREATE",
                        "SUCCESS",
                        null,
                        context,
                        Map.of("label", profile.getLabel()));
            } else if (!CameraStreamProtocol.supports(adapterType)) {
                refreshProfile(profile, item, observedAt);
            }
            if (Objects.equals(selected.defaultIndex(), index)) defaultId = profile.getId();
        }
        return defaultId;
    }

    private Long ensureDevice(
            long sourceId,
            CameraAccessCatalog.Device item,
            Long targetDeviceId,
            Long initialGroup,
            Set<Long> createdDevices,
            Actor actor,
            LocalDateTime observedAt) {
        if (item == null) return null;
        CameraAccessImportPlanner.opaque(item.externalKey(), 512);
        Long mappedId = bindings.deviceId(sourceId, item.externalKey());
        if (targetDeviceId != null) {
            if (mappedId == null) bindings.bindDevice(sourceId, item.externalKey(), targetDeviceId);
            else if (!targetDeviceId.equals(mappedId))
                throw BusinessException.error(ErrorCode.CONFLICT);
            return targetDeviceId;
        }
        var current = mappedId == null ? null : devices.selectById(mappedId);
        if (current != null) {
            if (newer(observedAt, current.getInfoObservedAt())) {
                var update =
                        new LambdaUpdateWrapper<CameraDeviceEntity>()
                                .eq(CameraDeviceEntity::getId, current.getId())
                                .eq(CameraDeviceEntity::getVersion, current.getVersion())
                                .and(
                                        q ->
                                                q.isNull(CameraDeviceEntity::getInfoObservedAt)
                                                        .or()
                                                        .lt(
                                                                CameraDeviceEntity
                                                                        ::getInfoObservedAt,
                                                                observedAt))
                                .set(
                                        CameraDeviceEntity::getSourceName,
                                        observedText(item.name(), 128, current.getSourceName()))
                                .set(
                                        CameraDeviceEntity::getManufacturer,
                                        observedText(
                                                item.manufacturer(),
                                                128,
                                                current.getManufacturer()))
                                .set(
                                        CameraDeviceEntity::getModel,
                                        observedText(item.model(), 128, current.getModel()))
                                .set(
                                        CameraDeviceEntity::getFirmwareVersion,
                                        observedText(
                                                item.firmware(), 128, current.getFirmwareVersion()))
                                .set(
                                        CameraDeviceEntity::getSerialNumber,
                                        observedText(
                                                item.serialNumber(),
                                                128,
                                                current.getSerialNumber()))
                                .set(CameraDeviceEntity::getInfoObservedAt, observedAt);
                if (devices.update(null, update) != 1)
                    throw BusinessException.error(ErrorCode.VERSION_CONFLICT);
            }
            return current.getId();
        }
        var row = new CameraDeviceEntity();
        row.setDeviceType("UNKNOWN");
        row.setLifecycle(initialGroup == null ? "PENDING_ASSIGNMENT" : "ENABLED");
        row.setSourceName(optionalText(item.name(), 128));
        row.setManufacturer(optionalText(item.manufacturer(), 128));
        row.setModel(optionalText(item.model(), 128));
        row.setFirmwareVersion(optionalText(item.firmware(), 128));
        row.setSerialNumber(optionalText(item.serialNumber(), 128));
        row.setInfoObservedAt(observedAt);
        row.setVersion(0L);
        row.setCreatedAt(now());
        row.setUpdatedAt(row.getCreatedAt());
        row.setCreatedBy(actor.userId());
        row.setUpdatedBy(actor.userId());
        devices.insert(row);
        bindings.bindDevice(sourceId, item.externalKey(), row.getId());
        if (initialGroup != null) memberships.add(row.getId(), initialGroup);
        createdDevices.add(row.getId());
        return row.getId();
    }

    private CameraProfileEntity insertProfile(
            long sourceId,
            long cameraId,
            CameraAccessCatalog.Profile item,
            String adapterType,
            Actor actor,
            LocalDateTime observedAt) {
        var row = new CameraProfileEntity();
        row.setSourceId(sourceId);
        row.setChannelId(cameraId);
        row.setExternalProfileKey(item.externalKey());
        row.setLabel(display(item.name(), 64, "码流"));
        row.setSourceLabel(optionalText(item.name(), 128));
        String usage = item.usageHint() == null ? "UNKNOWN" : item.usageHint();
        if (!Set.of("MAIN", "SUB", "THIRD", "CUSTOM", "UNKNOWN").contains(usage)) throw invalid();
        row.setUsageHint(usage);
        row.setUsageOrigin(
                "HIK_PLATFORM".equals(adapterType) || "UNKNOWN".equals(usage)
                        ? "UNKNOWN"
                        : "DEVICE_REPORTED");
        row.setEnabled(true);
        row.setVideoCodec(optionalText(item.codec(), 32));
        row.setWidth(positive(item.width()));
        row.setHeight(positive(item.height()));
        row.setBitrateKbps(item.bitrateKbps() == null ? null : (long) positive(item.bitrateKbps()));
        row.setFrameRate(frameRate(item.frameRate()));
        if (!CameraStreamProtocol.supports(adapterType) && !"HIK_PLATFORM".equals(adapterType)) {
            row.setParametersOrigin("CATALOG");
            row.setParametersObservedAt(observedAt);
        }
        row.setVersion(0L);
        row.setCreatedAt(now());
        row.setUpdatedAt(row.getCreatedAt());
        row.setCreatedBy(actor.userId());
        row.setUpdatedBy(actor.userId());
        profiles.insert(row);
        return row;
    }

    /** Catalog metadata cannot overwrite manual settings, media measurements or newer reads. */
    private void refreshProfile(
            CameraProfileEntity current,
            CameraAccessCatalog.Profile item,
            LocalDateTime observedAt) {
        if (!newer(observedAt, current.getParametersObservedAt())
                || current.getParametersOrigin() != null
                        && !Set.of("CATALOG", "UNKNOWN").contains(current.getParametersOrigin()))
            return;
        var update =
                new LambdaUpdateWrapper<CameraProfileEntity>()
                        .eq(CameraProfileEntity::getId, current.getId())
                        .eq(CameraProfileEntity::getVersion, current.getVersion())
                        .and(
                                q ->
                                        q.isNull(CameraProfileEntity::getParametersObservedAt)
                                                .or()
                                                .lt(
                                                        CameraProfileEntity
                                                                ::getParametersObservedAt,
                                                        observedAt))
                        .and(
                                q ->
                                        q.isNull(CameraProfileEntity::getParametersOrigin)
                                                .or()
                                                .in(
                                                        CameraProfileEntity::getParametersOrigin,
                                                        "CATALOG",
                                                        "UNKNOWN"))
                        .set(
                                CameraProfileEntity::getSourceLabel,
                                observedText(item.name(), 128, current.getSourceLabel()))
                        .set(
                                CameraProfileEntity::getVideoCodec,
                                observedText(item.codec(), 32, current.getVideoCodec()))
                        .set(
                                item.width() != null,
                                CameraProfileEntity::getWidth,
                                positive(item.width()))
                        .set(
                                item.height() != null,
                                CameraProfileEntity::getHeight,
                                positive(item.height()))
                        .set(
                                item.bitrateKbps() != null,
                                CameraProfileEntity::getBitrateKbps,
                                positive(item.bitrateKbps()))
                        .set(CameraProfileEntity::getParametersOrigin, "CATALOG")
                        .set(CameraProfileEntity::getParametersObservedAt, observedAt);
        if (item.frameRate() != null) {
            update.set(CameraProfileEntity::getFrameRate, frameRate(item.frameRate()));
        }
        if (profiles.update(null, update) != 1)
            throw BusinessException.error(ErrorCode.VERSION_CONFLICT);
    }

    private static boolean newer(LocalDateTime observedAt, LocalDateTime previous) {
        // Legacy pending jobs have no reading timestamp and must not refresh existing observations.
        return observedAt != null && (previous == null || observedAt.isAfter(previous));
    }

    private static String observedText(String value, int max, String previous) {
        String next = optionalText(value, max);
        return next == null ? previous : next;
    }

    private static Integer positive(Integer value) {
        if (value != null && value <= 0) throw invalid();
        return value;
    }

    private static BigDecimal frameRate(Double value) {
        if (value == null) return null;
        if (!Double.isFinite(value) || value <= 0 || value > 99999.999) throw invalid();
        return BigDecimal.valueOf(value);
    }

    private static String optionalText(String value, int max) {
        if (value == null || value.isBlank()) return null;
        // Observation labels are bounded presentation, never identity keys.
        String safe = value.strip().replaceAll("[\\p{Cc}]", " ");
        return safe.codePointCount(0, safe.length()) > max
                ? safe.substring(0, safe.offsetByCodePoints(0, max))
                : safe;
    }

    private static String display(String value, int max, String fallback) {
        String result = optionalText(value, max);
        return result == null ? fallback : result;
    }

    private LocalDateTime now() {
        return PlatformTime.now(clock);
    }

    private static BusinessException invalid() {
        return CameraSourceRules.invalid();
    }
}
