package com.streamfusion.platform.camera.device.service;

import static com.streamfusion.platform.support.AccessDriverFixtures.profileClassification;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

import com.streamfusion.platform.camera.device.entity.CameraChannelEntity;
import com.streamfusion.platform.camera.device.entity.CameraProfileEntity;
import com.streamfusion.platform.camera.device.mapper.CameraChannelMapper;
import com.streamfusion.platform.camera.device.mapper.CameraProfileMapper;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class CameraPlaybackProfilesTest {
    final CameraChannelMapper channels = mock(CameraChannelMapper.class);
    final CameraProfileMapper profiles = mock(CameraProfileMapper.class);
    final CameraPlaybackProfiles selector =
            new CameraPlaybackProfiles(channels, profiles, profileClassification());
    final CameraChannelEntity channel = new CameraChannelEntity();
    final CameraProfileEntity main = profile(20L, "MAIN", true);
    final CameraProfileEntity sub = profile(21L, "SUB", true);

    @BeforeEach
    void setup() {
        channel.setId(10L);
        channel.setLifecycle("ENABLED");
        channel.setDefaultPreviewProfileId(sub.getId());
        when(channels.selectById(10L)).thenReturn(channel);
        when(profiles.selectList(any())).thenReturn(List.of(main, sub));
    }

    @Test
    void explicitProfileAndUsagePrecedeTheConfiguredDefault() {
        assertThat(selector.select(10L, "20", "SUB")).isEqualTo(main.streamProfile());
        assertThat(selector.select(10L, null, "MAIN")).isEqualTo(main.streamProfile());
        assertThat(selector.select(10L, null, null)).isEqualTo(sub.streamProfile());
        assertThat(selector.select(10L, "99", null)).isNull();
    }

    @Test
    void disabledProfileIsNotChosenByDefaultButAnExplicitChoiceRemainsDiagnosable() {
        sub.setEnabled(false);
        assertThat(selector.select(10L, null, "SUB")).isEqualTo(main.streamProfile());
        assertThat(selector.select(10L, "21", null)).isEqualTo(sub.streamProfile());
        main.setEnabled(false);
        assertThat(selector.select(10L, null, null)).isNull();
    }

    @Test
    void missingOrDisabledChannelIsRejectedBeforeProfileSelection() {
        when(channels.selectById(10L)).thenReturn(null);
        assertThatThrownBy(() -> selector.select(10L, null, null)).hasMessage("CAMERA_NOT_FOUND");
        when(channels.selectById(10L)).thenReturn(channel);
        channel.setLifecycle("DISABLED");
        assertThatThrownBy(() -> selector.select(10L, null, null)).hasMessage("CAMERA_DISABLED");
        verifyNoInteractions(profiles);
    }

    @Test
    void renewalRequiresBothChannelAndSavedProfileToRemainEnabled() {
        when(profiles.selectById(20L)).thenReturn(main);
        assertThat(selector.enabled(10L, 20L)).isEqualTo(main.streamProfile());
        main.setEnabled(false);
        assertThat(selector.enabled(10L, 20L)).isNull();
        main.setEnabled(true);
        channel.setLifecycle("DISABLED");
        assertThat(selector.enabled(10L, 20L)).isNull();
    }

    private static CameraProfileEntity profile(long id, String usage, boolean enabled) {
        var profile = new CameraProfileEntity();
        profile.setId(id);
        profile.setChannelId(10L);
        profile.setUsageHint(usage);
        profile.setUsageOrigin("MANUAL");
        profile.setEnabled(enabled);
        return profile;
    }
}
