package com.streamfusion.platform.algorithm.task.service.impl;

import com.fasterxml.jackson.databind.JsonNode;
import com.streamfusion.platform.algorithm.task.pojo.entity.TaskAssignmentEntity;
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

    record Source(CameraStreamProfile profile, String fingerprint, boolean forwardsCredentials) {}

    static boolean requestsRecording(JsonNode spec) {
        for (var binding : spec.path("scenarios"))
            if (binding.path("evidence").path("recordingAuthorized").asBoolean(false)) return true;
        return false;
    }

    boolean permitsRecording(JsonNode spec, TaskAssignmentEntity assignment) {
        if (!requestsRecording(spec)) return true;
        long camera = spec.path("camera").path("cameraId").asLong();
        return assignment.videoRevokedAt() == null && scopes.recordingAllowed(camera) == 1;
    }

    // Serialize new video allocations with revocation on the same channel.
    boolean lockRecordingIfNeeded(JsonNode spec) {
        return !requestsRecording(spec)
                || scopes.lockRecordingGrant(spec.path("camera").path("cameraId").asLong()) != null;
    }

    Source current(JsonNode camera) {
        long channel = camera.path("cameraId").asLong();
        var profile = profiles.enabled(channel, camera.path("streamProfileId").asLong());
        if (profile == null || profile.channelId() != channel || scopes.enabledOwner(channel) != 1)
            return null;
        try {
            var info = locators.connectionInfo(profile);
            return new Source(profile, info.fingerprint(), info.forwardsCredentials());
        } catch (CameraAdapterException ex) {
            return null;
        }
    }
}
