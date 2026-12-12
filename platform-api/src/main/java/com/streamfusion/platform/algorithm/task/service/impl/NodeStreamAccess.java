package com.streamfusion.platform.algorithm.task.service.impl;

import com.fasterxml.jackson.databind.JsonNode;
import com.streamfusion.platform.algorithm.task.mapper.TaskAssignmentMapper;
import com.streamfusion.platform.algorithm.task.pojo.vo.NodeStreamVo;
import com.streamfusion.platform.common.exception.BusinessException;
import com.streamfusion.platform.common.exception.ErrorCode;
import com.streamfusion.platform.common.util.PlatformTime;
import com.streamfusion.platform.media.preview.PreviewDeadline;
import com.streamfusion.platform.media.preview.source.PreviewLocatorService;
import com.streamfusion.platform.nodes.AlgorithmNodeTokenStore;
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
    private final AlgorithmNodeTokenStore tokenStore;
    private final TaskLookupService lookup;
    private final TaskSourceConnection sources;
    private final TaskAssignmentMapper assignments;
    private final PreviewLocatorService locators;

    public NodeStreamVo resolve(String node, UUID instance, long id, long version) {
        var a = tasks.owned(node, instance, id, version);
        var spec = docs.read(tasks.content(id, version), JsonNode.class);
        var camera = spec.path("camera");
        Runnable check =
                () -> {
                    var grant = tasks.owned(node, instance, id, version);
                    var t = lookup.task(a.task(), false);
                    if (!sources.permitsRecording(spec, grant)
                            || !"RUNNING".equals(t.getDesiredState())
                            || t.getPublishedVersion() != version
                            || !Objects.equals(t.getActiveAssignmentId(), id)
                            || !Set.of("ACCEPTED", "RUNNING").contains(grant.state())
                            || grant.lease() == null
                            || !grant.lease().isAfter(PlatformTime.nowMicros(clock)))
                        throw BusinessException.error(ErrorCode.CONFLICT);
                };
        check.run();
        var source = sources.current(camera);
        if (source == null
                || a.sourceFingerprint() != null
                        && !a.sourceFingerprint().equals(source.fingerprint()))
            throw BusinessException.error(ErrorCode.CONFLICT);
        var location =
                locators.resolve(
                        source.profile(),
                        source.fingerprint(),
                        check,
                        PreviewDeadline.after(Duration.ofSeconds(8)));
        if (location.uri().getRawUserInfo() != null
                && !tokenStore.isCredentialedStreamAllowed(node))
            throw BusinessException.error(ErrorCode.FORBIDDEN);
        var current = sources.current(camera);
        if (current == null || !current.fingerprint().equals(source.fingerprint()))
            throw BusinessException.error(ErrorCode.CONFLICT);
        if (assignments.bindSource(id, version, source.fingerprint(), PlatformTime.nowMicros(clock))
                        == 0
                && !source.fingerprint()
                        .equals(tasks.owned(node, instance, id, version).sourceFingerprint()))
            throw BusinessException.error(ErrorCode.CONFLICT);
        check.run();
        return new NodeStreamVo(location.uri().toASCIIString());
    }
}
