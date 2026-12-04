package com.streamfusion.platform.algorithm.task.service.impl;

import com.fasterxml.jackson.databind.JsonNode;
import com.streamfusion.platform.algorithm.task.config.AlgorithmNodeProperties;
import com.streamfusion.platform.algorithm.task.pojo.vo.NodeStreamVo;
import com.streamfusion.platform.camera.device.service.CameraPlaybackProfiles;
import com.streamfusion.platform.camera.scope.mapper.CameraScopeMapper;
import com.streamfusion.platform.common.exception.BusinessException;
import com.streamfusion.platform.common.exception.ErrorCode;
import com.streamfusion.platform.common.util.PlatformTime;
import com.streamfusion.platform.media.preview.PreviewDeadline;
import com.streamfusion.platform.media.preview.source.PreviewLocatorService;
import java.time.Clock;
import java.time.Duration;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

@Service
@RequiredArgsConstructor
public class NodeStreamAccess {
    private final TaskDocuments docs;
    private final Clock clock;
    private final NodeTaskService tasks;
    private final AlgorithmNodeProperties settings;
    private final TaskLookupService lookup;
    private final CameraPlaybackProfiles profiles;
    private final CameraScopeMapper scopes;
    private final PreviewLocatorService locators;

    public NodeStreamVo resolve(String node, UUID instance, long id, long version) {
        var a = tasks.owned(node, instance, id, version);
        var camera = docs.read(tasks.content(id, version), JsonNode.class).path("camera");
        long channel = camera.path("cameraId").asLong();
        long profileId = camera.path("streamProfileId").asLong();
        Runnable check =
                () -> {
                    var grant = tasks.owned(node, instance, id, version);
                    var t = lookup.task(a.task(), false);
                    var profile = profiles.enabled(channel, profileId);
                    if (!"RUNNING".equals(t.getDesiredState())
                            || t.getPublishedVersion() != version
                            || !Objects.equals(t.getActiveAssignmentId(), id)
                            || !Set.of("ACCEPTED", "RUNNING").contains(grant.state())
                            || grant.lease() == null
                            || !grant.lease().isAfter(PlatformTime.nowMicros(clock))
                            || scopes.enabledOwner(channel) != 1
                            || profile == null
                            || profile.channelId() != channel)
                        throw BusinessException.error(ErrorCode.CONFLICT);
                };
        check.run();
        var profile = profiles.select(channel, Long.toString(profileId), null);
        if (profile == null || !profile.enabled())
            throw BusinessException.error(ErrorCode.CONFLICT);
        var location =
                locators.resolve(profile, check, PreviewDeadline.after(Duration.ofSeconds(8)));
        if (location.uri().getRawUserInfo() != null
                && !settings.getCredentialedStreamNodes().contains(node))
            throw BusinessException.error(ErrorCode.FORBIDDEN);
        return new NodeStreamVo(location.uri().toASCIIString());
    }
}
