package com.streamfusion.platform.camera.device.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.streamfusion.platform.camera.device.entity.CameraChannelEntity;
import com.streamfusion.platform.camera.device.entity.CameraProfileEntity;
import com.streamfusion.platform.camera.device.mapper.CameraChannelMapper;
import com.streamfusion.platform.camera.device.mapper.CameraDeviceGroupRow;
import com.streamfusion.platform.camera.device.mapper.CameraDeviceMapper;
import com.streamfusion.platform.camera.device.mapper.CameraProfileMapper;
import com.streamfusion.platform.camera.driver.profile.CameraStreamClassification;
import com.streamfusion.platform.camera.driver.registry.StreamLocatorAdapterRegistry;
import com.streamfusion.platform.camera.group.CameraGroupService;
import com.streamfusion.platform.camera.group.vo.CameraGroupVo;
import com.streamfusion.platform.camera.locator.entity.CameraLocatorEntity;
import com.streamfusion.platform.camera.locator.mapper.CameraLocatorMapper;
import com.streamfusion.platform.camera.scope.CameraAccessService;
import com.streamfusion.platform.camera.scope.mapper.CameraScopeMapper;
import com.streamfusion.platform.camera.source.mapper.CameraSourceMapper;
import com.streamfusion.platform.camera.status.query.CameraStatusPageRow;
import com.streamfusion.platform.common.exception.BusinessException;
import com.streamfusion.platform.common.exception.ErrorCode;
import com.streamfusion.platform.common.pojo.dto.PageQueryDto;
import com.streamfusion.platform.common.pojo.vo.PageResultVo;
import com.streamfusion.platform.common.util.SqlPatterns;
import com.streamfusion.platform.common.validation.DecimalInput;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
public class CameraPreviewCatalog {
    public record Profile(
            String streamProfileId,
            String label,
            String usage,
            boolean enabled,
            boolean configured,
            String videoCodec,
            Integer width,
            Integer height,
            BigDecimal frameRate,
            Long bitrateKbps) {}

    public record Device(String deviceId, String name, long channelCount, List<String> groupIds) {}

    public record DevicePage(
            List<Device> items, int page, int size, long total, List<CameraGroupVo> groups) {}

    public record Channel(
            String channelId,
            String name,
            String deviceId,
            String deviceName,
            String defaultPreviewProfileId,
            List<Profile> profiles) {}

    private final CameraAccessService access;
    private final CameraChannelMapper channels;
    private final CameraDeviceMapper devices;
    private final CameraProfileMapper profiles;
    private final CameraScopeMapper scopes;
    private final CameraGroupService groups;
    private final CameraLocatorMapper locatorRows;
    private final CameraSourceMapper sources;
    private final StreamLocatorAdapterRegistry locators;
    private final CameraStreamClassification classification;

    @Transactional(readOnly = true)
    public DevicePage devices(PageQueryDto input, String name) {
        var visibility = access.visibility(access.readActor());
        var page =
                channels.previewDevicePage(
                        input.toPage(), search(name), locators.supportedKinds(), visibility);
        if (page.getRecords().isEmpty())
            return new DevicePage(
                    List.of(), input.getPage(), input.getSize(), page.getTotal(), List.of());
        var ids = page.getRecords().stream().map(CameraDeviceGroupRow::getDeviceId).toList();
        var memberships = scopes.deviceGroups(ids);
        if (memberships.size() > 10000) throw BusinessException.error(ErrorCode.CONFLICT);
        var byDevice = new HashMap<Long, List<String>>();
        for (var entry : memberships)
            byDevice.computeIfAbsent(entry.getDeviceId(), ignored -> new ArrayList<>())
                    .add(entry.getGroupId().toString());
        var items =
                page.getRecords().stream()
                        .map(
                                row ->
                                        new Device(
                                                row.getDeviceId().toString(),
                                                row.getName(),
                                                row.getChannelCount(),
                                                byDevice.getOrDefault(
                                                        row.getDeviceId(), List.of())))
                        .toList();
        return new DevicePage(
                items, input.getPage(), input.getSize(), page.getTotal(), groups.visibleTree());
    }

    @Transactional(readOnly = true)
    public PageResultVo<Channel> channels(String rawDeviceId, PageQueryDto input) {
        var visibility = access.visibility(access.readActor());
        long deviceId = DecimalInput.id(rawDeviceId, "deviceId");
        if (devices.visible(deviceId, visibility) != 1)
            throw BusinessException.error(ErrorCode.NOT_FOUND);
        var page =
                channels.previewDeviceChannels(
                        input.toPage(), deviceId, locators.supportedKinds(), visibility);
        return PageResultVo.from(page, channelViews(page.getRecords()));
    }

    @Transactional(readOnly = true)
    public Channel channel(String rawChannelId) {
        long channelId = DecimalInput.id(rawChannelId, "channelId");
        var row =
                channels.previewChannel(
                        channelId,
                        locators.supportedKinds(),
                        access.visibility(access.readActor()));
        if (row == null) throw BusinessException.error(ErrorCode.NOT_FOUND);
        return channelViews(List.of(row)).getFirst();
    }

    private List<Channel> channelViews(List<CameraStatusPageRow> rows) {
        if (rows.isEmpty()) return List.of();
        var ids = rows.stream().map(CameraChannelEntity::getId).toList();
        var profileRows =
                profiles.selectList(
                        new LambdaQueryWrapper<CameraProfileEntity>()
                                .in(CameraProfileEntity::getChannelId, ids)
                                .orderByAsc(CameraProfileEntity::getId));
        if (profileRows.isEmpty())
            return rows.stream().map(row -> channel(row, List.of())).toList();
        var allLocators =
                locatorRows
                        .selectByIds(profileRows.stream().map(CameraProfileEntity::getId).toList())
                        .stream()
                        .collect(
                                Collectors.toMap(
                                        CameraLocatorEntity::getProfileId, value -> value));
        var enabledSources =
                sources
                        .selectByIds(
                                profileRows.stream()
                                        .map(CameraProfileEntity::getSourceId)
                                        .distinct()
                                        .toList())
                        .stream()
                        .filter(source -> Boolean.TRUE.equals(source.getEnabled()))
                        .map(source -> source.getId())
                        .collect(Collectors.toSet());
        Map<Long, List<Profile>> viewByChannel = new HashMap<>();
        for (var p : profileRows) {
            viewByChannel
                    .computeIfAbsent(p.getChannelId(), ignored -> new ArrayList<>())
                    .add(
                            profile(
                                    p,
                                    enabledSources.contains(p.getSourceId())
                                            && configured(allLocators.get(p.getId()))));
        }
        return rows.stream()
                .map(row -> channel(row, viewByChannel.getOrDefault(row.getId(), List.of())))
                .toList();
    }

    private static Channel channel(CameraStatusPageRow row, List<Profile> profiles) {
        return new Channel(
                row.getId().toString(),
                row.getName(),
                row.getDeviceId().toString(),
                row.getDeviceName(),
                row.getDefaultPreviewProfileId() == null
                        ? null
                        : row.getDefaultPreviewProfileId().toString(),
                profiles);
    }

    private static String search(String value) {
        if (value == null || value.isBlank()) return null;
        String keyword = value.strip();
        if (keyword.codePointCount(0, keyword.length()) > 128
                || keyword.codePoints().anyMatch(Character::isISOControl))
            throw BusinessException.error(ErrorCode.VALIDATION_ERROR);
        return SqlPatterns.escapeLike(keyword);
    }

    private boolean configured(CameraLocatorEntity locator) {
        if (locator == null || !locators.supports(locator.getLocatorKind())) return false;
        return com.streamfusion.platform.camera.locator.CameraLocatorConfiguration.stored(locator);
    }

    private Profile profile(CameraProfileEntity p, boolean configured) {
        return new Profile(
                p.getId().toString(),
                p.getLabel(),
                classification
                        .classify(p.getUsageHint(), p.getUsageOrigin(), p.getSourceLabel())
                        .usageHint(),
                Boolean.TRUE.equals(p.getEnabled()),
                configured,
                p.getVideoCodec(),
                p.getWidth(),
                p.getHeight(),
                p.getFrameRate(),
                p.getBitrateKbps());
    }
}
