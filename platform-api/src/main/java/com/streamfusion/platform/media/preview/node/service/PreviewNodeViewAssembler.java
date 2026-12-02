package com.streamfusion.platform.media.preview.node.service;

import com.streamfusion.platform.media.preview.node.config.PreviewNodeProperties;
import com.streamfusion.platform.media.preview.node.repository.PreviewNodeRepository;
import java.time.Instant;
import java.util.List;

/** Assembles read-only status views for managed, direct ZLM, and local preview runtimes. */
final class PreviewNodeViewAssembler {
    private final PreviewNodeRepository repository;
    private final PreviewNodeProperties properties;
    private final PreviewNodeObservationCache cache;

    PreviewNodeViewAssembler(
            PreviewNodeRepository repository,
            PreviewNodeProperties properties,
            PreviewNodeObservationCache cache) {
        this.repository = repository;
        this.properties = properties;
        this.cache = cache;
    }

    List<PreviewNodeManager.NodeStatus> statuses(PreviewScheduler scheduler) {
        return repository.nodes().stream()
                .map(
                        n -> {
                            var observed = cache.rawObservation(n.nodeId());
                            var direct = cache.rawDirectObservation(n.nodeId());
                            var snapshot = cache.cached(n.nodeId());
                            var capacity = scheduler.capacity(n.nodeId());
                            return new PreviewNodeManager.NodeStatus(
                                    n.nodeId(),
                                    n.kind(),
                                    n.local()
                                            ? "本机"
                                            : n.zlm() != null
                                                    ? n.zlm().name()
                                                    : n.connection().name(),
                                    n.mode(),
                                    n.version(),
                                    n.priority(),
                                    n.budget(),
                                    capacity.usage(),
                                    n.local()
                                            ? scheduler.localState()
                                            : n.zlm() != null
                                                    ? direct != null
                                                                    && direct.reason() == null
                                                                    && direct.at()
                                                                            .isAfter(
                                                                                    Instant.now()
                                                                                            .minusSeconds(
                                                                                                    15))
                                                            ? "READY"
                                                            : "UNKNOWN"
                                                    : snapshot == null
                                                            ? "UNKNOWN"
                                                            : snapshot.state(),
                                    capacity.reasonCode() != null
                                            ? capacity.reasonCode()
                                            : n.zlm() != null
                                                    ? direct == null ? null : direct.reason()
                                                    : observed == null ? null : observed.reason(),
                                    n.local()
                                            ? Instant.now()
                                            : n.zlm() != null
                                                    ? direct == null ? null : direct.at()
                                                    : observed == null ? null : observed.at(),
                                    n.connection() == null
                                            ? null
                                            : n.connection().controlUri().toString(),
                                    n.zlm() == null ? null : n.zlm().apiUri().toString(),
                                    n.connection() == null
                                            ? null
                                            : n.connection().certificateSha256(),
                                    n.local()
                                            ? null
                                            : n.zlm() != null
                                                    ? n.zlm().mediaAddress()
                                                    : n.connection().mediaAddress(),
                                    n.configVersion(),
                                    cache.directVersion(n.nodeId()),
                                    n.zlm() == null ? null : cache.directLoad(n),
                                    snapshot,
                                    n.local()
                                            ? scheduler.localProtection()
                                            : snapshot == null ? null : snapshot.protection(),
                                    n.opsSource());
                        })
                .toList();
    }

    PreviewNodeManager.View view(String nodeId) {
        var node = nodeId == null ? repository.node() : repository.node(nodeId);
        var entry = node == null ? null : cache.rawObservation(node.nodeId());
        var observation = entry == null ? null : entry.snapshot();
        var observedAt = entry == null ? null : entry.at();
        var reason = entry == null ? null : entry.reason();
        boolean fresh = observedAt != null && observedAt.isAfter(Instant.now().minusSeconds(15));
        return new PreviewNodeManager.View(
                node == null ? "LOCAL" : node.mode(),
                node == null ? -1 : node.version(),
                node == null ? null : node.connection().nodeId(),
                node == null ? null : node.connection().name(),
                node == null ? null : node.connection().controlUri().toString(),
                node == null ? null : node.connection().mediaAddress(),
                node == null ? null : node.configVersion(),
                reason != null ? "UNREACHABLE" : !fresh ? "UNKNOWN" : observation.state(),
                reason,
                observedAt,
                observation,
                repository.viewers().size(),
                !properties.connectionFile().isBlank());
    }
}
