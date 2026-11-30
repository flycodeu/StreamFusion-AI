package com.streamfusion.platform.media.preview;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.streamfusion.platform.camera.locator.StreamLocatorAdapterRegistry;
import com.streamfusion.platform.camera.mapper.CameraChannelMapper;
import com.streamfusion.platform.camera.mapper.CameraDeviceGroupRow;
import com.streamfusion.platform.camera.mapper.CameraDeviceMapper;
import com.streamfusion.platform.camera.mapper.CameraLocatorMapper;
import com.streamfusion.platform.camera.mapper.CameraProfileMapper;
import com.streamfusion.platform.camera.mapper.CameraScopeMapper;
import com.streamfusion.platform.camera.mapper.CameraSourceMapper;
import com.streamfusion.platform.camera.pojo.entity.CameraChannelEntity;
import com.streamfusion.platform.camera.pojo.entity.CameraLocatorEntity;
import com.streamfusion.platform.camera.pojo.entity.CameraProfileEntity;
import com.streamfusion.platform.camera.service.CameraAccessService;
import com.streamfusion.platform.camera.service.CameraGroupService;
import com.streamfusion.platform.camera.service.CameraStreamClassification;
import com.streamfusion.platform.camera.status.query.CameraStatusPageRow;
import com.streamfusion.platform.common.exception.BusinessException;
import com.streamfusion.platform.common.exception.ErrorCode;
import com.streamfusion.platform.common.pojo.vo.PageResultVo;
import com.streamfusion.platform.common.util.SqlPatterns;
import com.streamfusion.platform.common.validation.DecimalInput;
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
public class PreviewCatalogService {
    private final CameraAccessService access;
    private final CameraChannelMapper channels;
    private final CameraDeviceMapper devices;
    private final CameraProfileMapper profiles;
    private final CameraScopeMapper scopes;
    private final CameraGroupService groups;
    private final CameraLocatorMapper locatorRows;
    private final CameraSourceMapper sources;
    private final StreamLocatorAdapterRegistry locators;

    @Transactional(readOnly = true)
    public PreviewModels.DevicePage devices(PreviewModels.CatalogQuery input) {
        var visibility = access.visibility(access.readActor());
        var page =
                channels.previewDevicePage(
                        input.toPage(),
                        search(input.getName()),
                        locators.supportedKinds(),
                        visibility);
        if (page.getRecords().isEmpty())
            return new PreviewModels.DevicePage(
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
                                        new PreviewModels.Device(
                                                row.getDeviceId().toString(),
                                                row.getName(),
                                                row.getChannelCount(),
                                                byDevice.getOrDefault(
                                                        row.getDeviceId(), List.of())))
                        .toList();
        return new PreviewModels.DevicePage(
                items, input.getPage(), input.getSize(), page.getTotal(), groups.visibleTree());
    }

    @Transactional(readOnly = true)
    public PageResultVo<PreviewModels.Channel> channels(
            String rawDeviceId, PreviewModels.CatalogQuery input) {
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
    public PreviewModels.Channel channel(String rawChannelId) {
        long channelId = DecimalInput.id(rawChannelId, "channelId");
        var row =
                channels.previewChannel(
                        channelId,
                        locators.supportedKinds(),
                        access.visibility(access.readActor()));
        if (row == null) throw BusinessException.error(ErrorCode.NOT_FOUND);
        return channelViews(List.of(row)).getFirst();
    }

    private List<PreviewModels.Channel> channelViews(List<CameraStatusPageRow> rows) {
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
        Map<Long, List<PreviewModels.Profile>> viewByChannel = new HashMap<>();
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

    private static PreviewModels.Channel channel(
            CameraStatusPageRow row, List<PreviewModels.Profile> profiles) {
        return new PreviewModels.Channel(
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

    private PreviewModels.Profile profile(CameraProfileEntity p, boolean configured) {
        return new PreviewModels.Profile(
                p.getId().toString(),
                p.getLabel(),
                usage(p),
                Boolean.TRUE.equals(p.getEnabled()),
                configured,
                p.getVideoCodec(),
                p.getWidth(),
                p.getHeight(),
                p.getFrameRate(),
                p.getBitrateKbps());
    }

    static String usage(CameraProfileEntity p) {
        return CameraStreamClassification.classify(
                        p.getUsageHint(), p.getUsageOrigin(), p.getSourceLabel())
                .usageHint();
    }
}
