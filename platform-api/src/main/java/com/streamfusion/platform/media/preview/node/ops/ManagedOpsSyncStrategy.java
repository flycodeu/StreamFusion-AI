package com.streamfusion.platform.media.preview.node.ops;

import com.streamfusion.platform.media.preview.PreviewFailure;
import com.streamfusion.platform.media.preview.control.PreviewBudget;
import com.streamfusion.platform.media.preview.node.repository.PreviewNodeRepository;
import com.streamfusion.platform.media.preview.node.service.PreviewNodeManager;
import java.util.function.BiConsumer;

/** Ops synchronization strategy for managed preview-node runtimes. */
final class ManagedOpsSyncStrategy implements OpsSyncStrategy {
    private final PreviewNodeRepository nodes;
    private final PreviewNodeManager manager;
    private final OpsPreviewCatalog ops;

    ManagedOpsSyncStrategy(
            PreviewNodeRepository nodes, PreviewNodeManager manager, OpsPreviewCatalog ops) {
        this.nodes = nodes;
        this.manager = manager;
        this.ops = ops;
    }

    @Override
    public boolean supports(PreviewNodeRepository.Node node) {
        return node.zlm() == null;
    }

    @Override
    public Candidate prepare(
            PreviewNodeRepository.Node node,
            PreviewOpsSynchronization.Input input,
            BiConsumer<PreviewNodeRepository.Node, OpsNodeSource> selectedVerifier) {
        var selection = new OpsPreviewCatalog.Selection(input.instanceId(), input.releaseId());
        var prepared = ops.prepare(selection, manager);
        try {
            selectedVerifier.accept(node, prepared.source());
            var candidate = prepared.registration().connection();
            if (!node.nodeId().equals(candidate.nodeId())
                    || !node.connection().controlUri().equals(candidate.controlUri())
                    || !node.connection().mediaAddress().equals(candidate.mediaAddress())
                    || !node.connection().certificateSha256().equals(candidate.certificateSha256())
                    || !OpsSyncStrategy.sameSecret(
                            node.connection().tokenFile(), candidate.tokenFile()))
                throw new PreviewFailure("OPS_CONNECTION_CHANGED");
            var snapshot = prepared.registration().snapshot();
            if (snapshot.usage() != null && !PreviewBudget.Usage.empty().equals(snapshot.usage()))
                throw new PreviewFailure("NODE_RESOURCES_ACTIVE");
            PreviewOpsSynchronization.requireBudget(node.budget(), snapshot.budget());
            return new Candidate(
                    prepared.source(),
                    snapshot.configVersion(),
                    candidate.name(),
                    snapshot.budget(),
                    false,
                    prepared,
                    null,
                    null);
        } catch (RuntimeException failure) {
            ops.discard(prepared.tokenFile());
            throw failure;
        }
    }

    @Override
    public void commit(
            String id,
            Candidate candidate,
            PreviewOpsSynchronization.Input input,
            PreviewOpsSynchronization.Review review) {
        if (System.currentTimeMillis() - candidate.managed().registration().checkedAt() > 5000)
            throw new PreviewFailure("OPS_SYNC_REVIEW_CHANGED");
        nodes.synchronizeManaged(
                id,
                candidate.managed().registration().connection(),
                candidate.configVersion(),
                candidate.source(),
                input.version());
    }

    @Override
    public void afterCommit(PreviewNodeRepository.Node node, Candidate candidate) {
        ops.discardPrevious(candidate.managed(), manager);
    }

    @Override
    public void discard(Candidate candidate) {
        synchronized (manager) {
            if (!manager.credentialInUse(candidate.managed().tokenFile()))
                ops.discard(candidate.managed().tokenFile());
        }
    }

    @Override
    public String currentName(PreviewNodeRepository.Node node) {
        return node.connection().name();
    }

    @Override
    public String currentInstallPath(PreviewNodeRepository.Node node) {
        return null;
    }
}
