package com.streamfusion.platform.camera.device.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.streamfusion.platform.camera.device.entity.CameraProfileEntity;
import com.streamfusion.platform.camera.device.mapper.CameraChannelMapper;
import com.streamfusion.platform.camera.device.mapper.CameraProfileMapper;
import com.streamfusion.platform.camera.driver.profile.CameraStreamClassification;
import com.streamfusion.platform.camera.driver.spi.CameraAdapterException;
import com.streamfusion.platform.common.validation.DecimalInput;
import org.springframework.stereotype.Component;

/** Selects a saved profile without resolving addresses or allocating media resources. */
@Component
public class CameraPlaybackProfiles {
    private final CameraChannelMapper channels;
    private final CameraProfileMapper profiles;
    private final CameraStreamClassification classification;

    public CameraPlaybackProfiles(
            CameraChannelMapper channels,
            CameraProfileMapper profiles,
            CameraStreamClassification classification) {
        this.channels = channels;
        this.profiles = profiles;
        this.classification = classification;
    }

    public CameraStreamProfile select(long channelId, String profileId, String usage) {
        var profile = selectRow(channelId, profileId, usage);
        return profile == null ? null : profile.streamProfile();
    }

    private CameraProfileEntity selectRow(long channelId, String profileId, String usage) {
        var channel = channels.selectById(channelId);
        if (channel == null) throw new CameraAdapterException("CAMERA_NOT_FOUND");
        if (!"ENABLED".equals(channel.getLifecycle()))
            throw new CameraAdapterException("CAMERA_DISABLED");
        var values =
                profiles.selectList(
                        new LambdaQueryWrapper<CameraProfileEntity>()
                                .eq(CameraProfileEntity::getChannelId, channelId)
                                .orderByAsc(CameraProfileEntity::getId));
        if (profileId != null) {
            long id = DecimalInput.id(profileId, "streamProfileId");
            return values.stream().filter(p -> p.getId().equals(id)).findFirst().orElse(null);
        }
        var enabled = values.stream().filter(p -> Boolean.TRUE.equals(p.getEnabled())).toList();
        if (usage != null) {
            var match = enabled.stream().filter(p -> usage.equals(usage(p))).findFirst();
            if (match.isPresent()) return match.get();
        }
        var preferred =
                enabled.stream()
                        .filter(p -> p.getId().equals(channel.getDefaultPreviewProfileId()))
                        .findFirst();
        if (preferred.isPresent()) return preferred.get();
        return enabled.stream()
                .filter(p -> "MAIN".equals(usage(p)))
                .findFirst()
                .orElse(enabled.isEmpty() ? null : enabled.getFirst());
    }

    private String usage(CameraProfileEntity profile) {
        return classification
                .classify(
                        profile.getUsageHint(), profile.getUsageOrigin(), profile.getSourceLabel())
                .usageHint();
    }

    public CameraStreamProfile enabled(long channelId, Long profileId) {
        var channel = channels.selectById(channelId);
        var profile = profiles.selectById(profileId);
        return channel != null
                        && "ENABLED".equals(channel.getLifecycle())
                        && profile != null
                        && Boolean.TRUE.equals(profile.getEnabled())
                ? profile.streamProfile()
                : null;
    }
}
