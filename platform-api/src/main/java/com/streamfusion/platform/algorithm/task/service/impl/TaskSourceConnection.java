package com.streamfusion.platform.algorithm.task.service.impl;

import com.fasterxml.jackson.databind.JsonNode;
import com.streamfusion.platform.camera.device.service.CameraPlaybackProfiles;
import com.streamfusion.platform.camera.device.service.CameraStreamProfile;
import com.streamfusion.platform.camera.driver.spi.CameraAdapterException;
import com.streamfusion.platform.camera.locator.CameraStreamLocator;
import com.streamfusion.platform.camera.scope.mapper.CameraScopeMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

@Component
@RequiredArgsConstructor
class TaskSourceConnection {
    private final CameraScopeMapper scopes;
    private final CameraPlaybackProfiles profiles;
    private final CameraStreamLocator locators;

    record Source(CameraStreamProfile profile, String fingerprint) {}

    Source current(JsonNode camera) {
        long channel = camera.path("cameraId").asLong();
        var profile = profiles.enabled(channel, camera.path("streamProfileId").asLong());
        if (profile == null || profile.channelId() != channel || scopes.enabledOwner(channel) != 1)
            return null;
        try {
            return new Source(profile, locators.connectionKey(profile));
        } catch (CameraAdapterException ex) {
            return null;
        }
    }
}
