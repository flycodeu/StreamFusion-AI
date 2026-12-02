package com.streamfusion.platform.media.preview.node.ops;

import com.streamfusion.platform.media.preview.PreviewDeadline;
import com.streamfusion.platform.media.preview.PreviewFailure;
import com.streamfusion.platform.media.preview.control.PreviewBudget;
import com.streamfusion.platform.media.preview.node.repository.PreviewNodeRepository;
import com.streamfusion.platform.media.preview.node.zlm.ZlmDirectGateway;
import com.streamfusion.platform.media.preview.node.zlm.ZlmDirectService;
import java.time.Duration;
import java.time.Instant;
import java.util.function.BiConsumer;

/** Ops synchronization strategy for dedicated ZLM HTTP instances. */
final class ZlmOpsSyncStrategy implements OpsSyncStrategy {
    private final PreviewNodeRepository nodes;
    private final OpsPreviewCatalog ops;
    private final ZlmDirectService zlm;
    private final ZlmDirectGateway gateway;

    ZlmOpsSyncStrategy(
            PreviewNodeRepository nodes,
            OpsPreviewCatalog ops,
            ZlmDirectService zlm,
            ZlmDirectGateway gateway) {
        this.nodes = nodes;
        this.ops = ops;
        this.zlm = zlm;
        this.gateway = gateway;
    }

    @Override
    public boolean supports(PreviewNodeRepository.Node node) {
        return node.zlm() != null;
    }

    @Override
    public Candidate prepare(
            PreviewNodeRepository.Node node,
            PreviewOpsSynchronization.Input input,
            BiConsumer<PreviewNodeRepository.Node, OpsNodeSource> selectedVerifier) {
        var selection = new OpsPreviewCatalog.Selection(input.instanceId(), input.releaseId());
        var handoff = ops.zlmHandoff(selection);
        var source = ops.source(handoff.connection());
        selectedVerifier.accept(node, source);
        var published = handoff.connection();
        if (published.credentialRevision() == null)
            throw new PreviewFailure("OPS_IDENTITY_REQUIRED");
        if (!node.zlm().apiUri().toString().equals(published.apiUrl())
                || !node.zlm().mediaAddress().equals(published.mediaAddress()))
            throw new PreviewFailure("OPS_CONNECTION_CHANGED");
        var limit =
                new PreviewBudget(
                        published.maxSources(),
                        published.maxViewers(),
                        0,
                        4,
                        published.maxSources() * 10240L,
                        published.maxViewers() * 10240L,
                        8192,
                        8192);
        PreviewOpsSynchronization.requireBudget(node.budget(), limit);
        var connection = zlm.prepareOpsConnection(node.nodeId(), handoff);
        try {
            boolean credentialChanged =
                    !OpsSyncStrategy.sameSecret(node.zlm().secretFile(), connection.secretFile());
            gateway.requireIdle(connection, PreviewDeadline.after(Duration.ofSeconds(4)));
            String configVersion =
                    OpsSyncStrategy.sha256Hex(
                            source.controllerId()
                                    + "|"
                                    + source.targetId()
                                    + "|"
                                    + source.instanceId()
                                    + "|"
                                    + source.releaseId()
                                    + "|"
                                    + published.apiUrl()
                                    + "|"
                                    + published.mediaAddress()
                                    + "|"
                                    + published.installPath()
                                    + "|"
                                    + published.credentialRevision());
            return new Candidate(
                    source,
                    configVersion,
                    connection.name(),
                    limit,
                    credentialChanged,
                    null,
                    connection,
                    published.installPath());
        } catch (RuntimeException failure) {
            zlm.discardOpsCredential(connection.secretFile());
            throw failure;
        }
    }

    @Override
    public void beforeCommit(Candidate candidate) {
        gateway.requireIdle(candidate.zlm(), PreviewDeadline.after(Duration.ofSeconds(4)));
    }

    @Override
    public void commit(
            String id,
            Candidate candidate,
            PreviewOpsSynchronization.Input input,
            PreviewOpsSynchronization.Review review) {
        if (review.checkedAt().isBefore(Instant.now().minusSeconds(5)))
            throw new PreviewFailure("OPS_SYNC_REVIEW_CHANGED");
        nodes.synchronizeZlm(
                id,
                candidate.zlm(),
                candidate.configVersion(),
                candidate.source(),
                candidate.installPath(),
                input.version());
    }

    @Override
    public void afterCommit(PreviewNodeRepository.Node node, Candidate candidate) {
        zlm.discardOpsCredential(node.zlm().secretFile());
    }

    @Override
    public void discard(Candidate candidate) {
        zlm.discardOpsCredential(candidate.zlm().secretFile());
    }

    @Override
    public String currentName(PreviewNodeRepository.Node node) {
        return node.zlm().name();
    }

    @Override
    public String currentInstallPath(PreviewNodeRepository.Node node) {
        return nodes.zlmInstallPath(node.nodeId());
    }
}
