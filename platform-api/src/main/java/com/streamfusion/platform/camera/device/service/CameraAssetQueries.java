package com.streamfusion.platform.camera.device.service;

import static com.streamfusion.platform.camera.device.service.CameraAssetRules.invalid;

import com.baomidou.mybatisplus.core.metadata.IPage;
import com.streamfusion.platform.camera.device.dto.CameraQueryDto;
import com.streamfusion.platform.camera.device.entity.CameraDeviceEntity;
import com.streamfusion.platform.camera.device.entity.CameraProfileEntity;
import com.streamfusion.platform.camera.device.mapper.CameraAssetRow;
import com.streamfusion.platform.camera.device.mapper.CameraChannelMapper;
import com.streamfusion.platform.camera.device.mapper.CameraDeviceMapper;
import com.streamfusion.platform.camera.device.vo.CameraAddressVo;
import com.streamfusion.platform.camera.device.vo.CameraDeviceGroupVo;
import com.streamfusion.platform.camera.device.vo.CameraDeviceVo;
import com.streamfusion.platform.camera.device.vo.CameraProfileVo;
import com.streamfusion.platform.camera.device.vo.CameraVo;
import com.streamfusion.platform.camera.driver.profile.CameraStreamClassification;
import com.streamfusion.platform.camera.group.CameraGroupService;
import com.streamfusion.platform.camera.locator.CameraLocatorService;
import com.streamfusion.platform.camera.scope.CameraAccessService;
import com.streamfusion.platform.camera.scope.CameraAccessService.Actor;
import com.streamfusion.platform.camera.source.CameraSourceQueries;
import com.streamfusion.platform.camera.status.query.CameraStatusQueryService;
import com.streamfusion.platform.common.exception.BusinessException;
import com.streamfusion.platform.common.exception.ErrorCode;
import com.streamfusion.platform.common.pojo.vo.PageResultVo;
import com.streamfusion.platform.common.util.PlatformTime;
import com.streamfusion.platform.common.util.SqlPatterns;
import com.streamfusion.platform.common.validation.DecimalInput;
import java.time.Instant;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

/**
 * Read projections and request-local display batches; transaction boundaries stay on the facade.
 */
@Service
@RequiredArgsConstructor
public class CameraAssetQueries {
    private final CameraChannelMapper channels;
    private final CameraDeviceMapper devices;
    private final CameraAccessService access;
    private final CameraSourceQueries sources;
    private final CameraLocatorService locators;
    private final CameraGroupService groups;
    private final CameraStatusQueryService status;
    private final CameraAssetRelations relations;
    private final CameraStreamClassification classification;

    PageResultVo<CameraVo> page(CameraQueryDto query) {
        if (query == null) throw invalid("query");
        Actor actor = access.readActor();
        var filter = queryFilter(query);
        return channelPage(
                channels.pageVisible(query.toPage(), filter, access.visibility(actor)), actor);
    }

    PageResultVo<CameraDeviceGroupVo> devicePage(CameraQueryDto query) {
        var actor = access.readActor();
        var filter = queryFilter(query);
        var visibility = access.visibility(actor);
        return devicePageView(
                devices.pageVisibleDevices(query.toPage(), filter, visibility), visibility);
    }

    private CameraChannelMapper.Filter queryFilter(CameraQueryDto query) {
        if (query == null) throw invalid("query");
        String name =
                SqlPatterns.escapeLike(CameraAssetRules.text(query.getName(), 128, "name", true));
        Long sourceId = optionalId(query.getSourceId(), "sourceId");
        Long groupId = optionalId(query.getGroupId(), "groupId");
        if (query.getLifecycle() != null
                && !CameraAssetRules.LIFECYCLES.contains(query.getLifecycle()))
            throw invalid("lifecycle");
        if (query.getAdapterType() != null && !sources.supportsAdapter(query.getAdapterType()))
            throw invalid("adapterType");
        return new CameraChannelMapper.Filter(
                name,
                sourceId,
                query.getAdapterType(),
                query.getLifecycle(),
                groupId == null
                        ? null
                        : groups.queryGroupIds(groupId, query.isIncludeDescendants()));
    }

    private PageResultVo<CameraDeviceGroupVo> devicePageView(
            IPage<com.streamfusion.platform.camera.device.mapper.CameraDeviceGroupRow> page,
            CameraAccessService.Visibility visibility) {
        var addresses =
                sources.displayAddresses(
                        page.getRecords().stream()
                                .map(row -> row.getSourceId())
                                .filter(Objects::nonNull)
                                .toList());
        var summaries = status.deviceSummaries(page.getRecords(), visibility);
        var paths =
                groups.paths(
                        page.getRecords().stream()
                                .map(row -> row.getGroupId())
                                .filter(Objects::nonNull)
                                .distinct()
                                .toList());
        return PageResultVo.from(
                page,
                page.getRecords().stream()
                        .map(
                                row ->
                                        new CameraDeviceGroupVo(
                                                row.getName(),
                                                row.isIdentified(),
                                                row.getManufacturer(),
                                                row.getVendorHint(),
                                                row.getModel(),
                                                row.getSourceDisplayName(),
                                                row.getSourceType(),
                                                row.getConnectionCategory(),
                                                row.getSourceId() == null
                                                        ? null
                                                        : addresses.get(row.getSourceId()),
                                                summaries.get(row.getDeviceId()),
                                                row.getChannelCount(),
                                                row.getEnabledCount(),
                                                row.getDisabledCount(),
                                                row.getPendingCount(),
                                                row.getGroupCount(),
                                                row.getGroupCount() == 1
                                                        ? paths.get(row.getGroupId())
                                                        : null,
                                                string(row.getDeviceId()),
                                                row.getLifecycle(),
                                                string(row.getVersion())))
                        .toList());
    }

    PageResultVo<CameraVo> channelsOfDevice(String deviceId, CameraQueryDto query) {
        long id = DecimalInput.id(deviceId, "deviceId");
        Actor actor = access.readActor();
        var visibility = access.visibility(actor);
        if (devices.visible(id, visibility) != 1)
            throw BusinessException.error(ErrorCode.NOT_FOUND);
        var filter = queryFilter(query);
        return channelPage(
                channels.pageDeviceChannels(query.toPage(), id, filter, visibility), actor);
    }

    /** Both channel lists batch shared display data once per page, without loading profiles. */
    private PageResultVo<CameraVo> channelPage(IPage<CameraAssetRow> page, Actor actor) {
        var rows = page.getRecords();
        var addresses =
                sources.displayAddresses(rows.stream().map(CameraAssetRow::getSourceId).toList());
        return PageResultVo.from(
                page,
                rows.stream()
                        .map(row -> view(row, actor, null, addresses.get(row.getSourceId())))
                        .toList());
    }

    CameraVo detail(String cameraId) {
        return detail(DecimalInput.id(cameraId, "cameraId"), access.readActor());
    }

    List<CameraProfileVo> profiles(String cameraId) {
        Actor actor = access.readActor();
        long id = DecimalInput.id(cameraId, "cameraId");
        access.requireVisible(id, actor);
        return profileViews(relations.profiles(id), actor);
    }

    CameraDeviceVo device(String deviceId) {
        Actor actor = access.readActor();
        access.requireSuper(actor);
        return deviceView(relations.device(DecimalInput.id(deviceId, "deviceId"), false));
    }

    CameraVo detail(long id, Actor actor) {
        CameraAssetRow row = channels.visible(id, access.visibility(actor));
        if (row == null) throw BusinessException.error(ErrorCode.NOT_FOUND);
        return view(
                row,
                actor,
                profileViews(relations.profiles(id), actor),
                sources.displayAddresses(List.of(row.getSourceId())).get(row.getSourceId()));
    }

    private static CameraVo view(
            CameraAssetRow row, Actor actor, List<CameraProfileVo> items, CameraAddressVo address) {
        CameraVo.DeviceSummary device =
                row.getDeviceId() == null
                        ? null
                        : new CameraVo.DeviceSummary(
                                row.getDeviceType(), row.getManufacturer(), row.getModel());
        return new CameraVo(
                row.getId().toString(),
                row.getName(),
                row.getRemark(),
                row.getSourceName(),
                row.getSourceDisplayName(),
                row.getSourceType(),
                row.getConnectionCategory(),
                address,
                row.getVendorHint(),
                device,
                row.getLifecycle(),
                string(row.getDefaultPreviewProfileId()),
                Boolean.TRUE.equals(row.getRecordingAllowed()),
                row.getVersion().toString(),
                instant(row.getCreatedAt()),
                instant(row.getUpdatedAt()),
                actor.superAdmin() ? row.getSourceId().toString() : null,
                actor.superAdmin() ? string(row.getSourceVersion()) : null,
                actor.superAdmin() ? string(row.getDeviceId()) : null,
                actor.superAdmin() ? row.getExternalChannelKey() : null,
                items);
    }

    private List<CameraProfileVo> profileViews(List<CameraProfileEntity> rows, Actor actor) {
        if (rows.isEmpty()) return List.of();
        Map<Long, Map<String, Object>> locatorSummaries =
                locators.summaries(
                        rows.stream().map(CameraProfileEntity::getId).toList(), actor.superAdmin());
        return rows.stream()
                .map(
                        profile ->
                                toProfileVo(
                                        profile,
                                        locatorSummaries.getOrDefault(
                                                profile.getId(), Map.of("configured", false))))
                .toList();
    }

    CameraProfileVo profileView(CameraProfileEntity value, Actor actor) {
        return toProfileVo(value, locators.summary(value.getId(), actor.superAdmin()));
    }

    private CameraProfileVo toProfileVo(
            CameraProfileEntity value, Map<String, Object> locatorSummary) {
        return new CameraProfileVo(
                value.getId().toString(),
                value.getLabel(),
                value.getUsageHint(),
                value.getUsageOrigin(),
                value.getEnabled(),
                value.getVideoCodec(),
                value.getWidth(),
                value.getHeight(),
                value.getFrameRate(),
                value.getBitrateKbps(),
                value.getAudioCodec(),
                value.getHasAudio(),
                instant(value.getParametersObservedAt()),
                value.getParametersOrigin(),
                value.getVersion().toString(),
                locatorSummary,
                classification.classify(
                        value.getUsageHint(), value.getUsageOrigin(), value.getSourceLabel()));
    }

    CameraDeviceVo deviceView(CameraDeviceEntity value) {
        var sourceId = devices.firstSourceId(value.getId());
        var source = sourceId == null ? null : sources.requireSource(sourceId);
        String name = value.getLocalName();
        if (name == null || name.isBlank()) {
            if (source != null && "DEVICE".equals(source.getConnectionCategory()))
                name = source.getName();
            if (name == null || name.isBlank()) name = value.getSourceName();
            if (name == null || name.isBlank()) name = "设备 " + value.getId();
        }
        return new CameraDeviceVo(
                value.getId().toString(),
                string(sourceId),
                value.getDeviceType(),
                value.getSourceName(),
                name,
                value.getLocalName(),
                value.getRemark(),
                source == null ? null : source.getVendorHint(),
                value.getManufacturer(),
                value.getModel(),
                value.getSerialNumber(),
                value.getFirmwareVersion(),
                instant(value.getInfoObservedAt()),
                value.getVersion().toString(),
                instant(value.getCreatedAt()),
                instant(value.getUpdatedAt()));
    }

    private static Long optionalId(String value, String field) {
        return value == null ? null : DecimalInput.id(value, field);
    }

    private static String string(Long value) {
        return value == null ? null : value.toString();
    }

    private static Instant instant(LocalDateTime value) {
        return PlatformTime.toInstant(value);
    }
}
