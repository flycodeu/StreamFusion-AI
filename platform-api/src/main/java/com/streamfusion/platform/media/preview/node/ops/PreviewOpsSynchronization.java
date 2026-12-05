package com.streamfusion.platform.media.preview.node.ops;

import com.streamfusion.platform.audit.pojo.dto.AuditContextDto;
import com.streamfusion.platform.audit.service.AuditService;
import com.streamfusion.platform.common.exception.BusinessException;
import com.streamfusion.platform.common.exception.ErrorCode;
import com.streamfusion.platform.media.preview.PreviewFailure;
import com.streamfusion.platform.media.preview.control.PreviewBudget;
import com.streamfusion.platform.media.preview.node.repository.PreviewNodeRepository;
import com.streamfusion.platform.media.preview.node.repository.PreviewReservationLedger;
import com.streamfusion.platform.media.preview.node.service.PreviewNodeAdministration;
import com.streamfusion.platform.media.preview.node.service.PreviewNodeManager;
import com.streamfusion.platform.media.preview.node.zlm.ZlmDirectGateway;
import com.streamfusion.platform.media.preview.node.zlm.ZlmDirectService;
import com.streamfusion.platform.system.access.service.AccessWriteLock;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Coordinates Ops deployment provenance binding and post-maintenance synchronization via {@link
 * OpsSyncStrategy} implementations; never re-enables scheduling automatically.
 */
@Service
public final class PreviewOpsSynchronization {
    public record Input(
            String controllerId,
            String targetId,
            String instanceId,
            String releaseId,
            long version,
            String digest) {}

    public record Review(
            String nodeId,
            long version,
            OpsNodeSource previousSource,
            OpsNodeSource candidateSource,
            String previousConfigVersion,
            String candidateConfigVersion,
            String previousName,
            String candidateName,
            String previousInstallPath,
            String candidateInstallPath,
            PreviewBudget retainedBudget,
            PreviewBudget candidateLimit,
            boolean credentialChanged,
            String digest,
            Instant checkedAt) {}

    private final PreviewNodeRepository nodes;
    private final PreviewReservationLedger ledger;
    private final PreviewNodeManager manager;
    private final PreviewNodeAdministration administration;
    private final AccessWriteLock coordination;
    private final AuditService audit;
    private final TransactionTemplate transactions;
    private final List<OpsSyncStrategy> strategies;

    public PreviewOpsSynchronization(
            PreviewNodeRepository nodes,
            PreviewReservationLedger ledger,
            PreviewNodeManager manager,
            PreviewNodeAdministration administration,
            OpsPreviewCatalog ops,
            ZlmDirectService zlm,
            ZlmDirectGateway gateway,
            AccessWriteLock coordination,
            AuditService audit,
            PlatformTransactionManager transactions) {
        this.nodes = nodes;
        this.ledger = ledger;
        this.manager = manager;
        this.administration = administration;
        this.coordination = coordination;
        this.audit = audit;
        this.transactions = new TransactionTemplate(transactions);
        this.strategies =
                List.of(
                        new ManagedOpsSyncStrategy(nodes, manager, ops),
                        new ZlmOpsSyncStrategy(nodes, ops, zlm, gateway));
    }

    public Review inspect(String id, Input input) {
        administration.administrator();
        var node = requireIdle(id, input);
        var strategy = strategyFor(node);
        var candidate = strategy.prepare(node, input, (n, s) -> requireSelected(n, input, s));
        try {
            return review(strategy, node, candidate);
        } finally {
            strategy.discard(candidate);
        }
    }

    public Review apply(String id, Input input, AuditContextDto context) {
        administration.administrator();
        var node = requireIdle(id, input);
        if (input.digest() == null || !input.digest().matches("[a-f0-9]{64}"))
            throw new PreviewFailure("OPS_SYNC_REVIEW_REQUIRED");
        var strategy = strategyFor(node);
        long generation = manager.maintenanceGeneration(id);
        var candidate = strategy.prepare(node, input, (n, s) -> requireSelected(n, input, s));
        try {
            var review = review(strategy, node, candidate);
            if (!review.digest().equals(input.digest()))
                throw new PreviewFailure("OPS_SYNC_REVIEW_CHANGED");
            strategy.beforeCommit(candidate);
            synchronized (manager) {
                transactions.executeWithoutResult(
                        status -> {
                            if (!coordination.acquire())
                                throw BusinessException.error(ErrorCode.FORBIDDEN);
                            long actor = administration.administrator();
                            manager.requireGeneration(id, generation);
                            var current = requireIdle(id, input);
                            requireIdentity(current, candidate.source());
                            if (isNoOpSync(current, candidate, review)) return;
                            strategy.commit(id, candidate, input, review);
                            audit.record(
                                    actor,
                                    "PREVIEW_NODE",
                                    null,
                                    "PREVIEW_NODE_OPS_SYNC",
                                    "SUCCESS",
                                    null,
                                    context,
                                    Map.of(
                                            "code",
                                            id,
                                            "name",
                                            candidate.name(),
                                            "mode",
                                            "DRAINING",
                                            "version",
                                            Long.toString(input.version() + 2)));
                        });
                manager.invalidate(id);
            }
            strategy.afterCommit(node, candidate);
            return review(strategy, nodes.node(id), candidate);
        } finally {
            // A successful CAS now references the new secret, so only unreferenced files are
            // removed.
            strategy.discard(candidate);
        }
    }

    private OpsSyncStrategy strategyFor(PreviewNodeRepository.Node node) {
        return strategies.stream()
                .filter(s -> s.supports(node))
                .findFirst()
                .orElseThrow(() -> new PreviewFailure("REMOTE_NODE_REQUIRED"));
    }

    private static boolean isNoOpSync(
            PreviewNodeRepository.Node current,
            OpsSyncStrategy.Candidate candidate,
            Review review) {
        return current.opsSource() != null
                && current.opsSource().releaseId().equals(candidate.source().releaseId())
                && current.configVersion().equals(candidate.configVersion())
                && review.previousName().equals(candidate.name())
                && Objects.equals(review.previousInstallPath(), candidate.installPath())
                && !candidate.credentialChanged();
    }

    private PreviewNodeRepository.Node requireIdle(String id, Input input) {
        var node = nodes.node(id);
        if (node == null || node.local()) throw new PreviewFailure("REMOTE_NODE_REQUIRED");
        if (input == null || node.version() != input.version())
            throw new PreviewFailure("NODE_CONFIGURATION_CHANGED");
        if (!"DRAINING".equals(node.mode())) throw new PreviewFailure("NODE_DRAIN_REQUIRED");
        var usage = ledger.usage(id);
        if (nodes.hasOwnership(id)
                || ledger.hasUnresolvedOperations(id)
                || usage == null
                || !PreviewBudget.Usage.empty().equals(usage))
            throw new PreviewFailure("NODE_DRAIN_REQUIRED");
        var requested =
                new OpsNodeSource(
                        input.controllerId(),
                        input.targetId(),
                        input.instanceId(),
                        input.releaseId(),
                        null);
        requireIdentity(node, requested);
        return node;
    }

    private void requireIdentity(PreviewNodeRepository.Node node, OpsNodeSource source) {
        if (source == null) throw new PreviewFailure("OPS_IDENTITY_REQUIRED");
        if (node.opsSource() != null && !node.opsSource().sameInstance(source))
            throw new PreviewFailure("OPS_INSTANCE_MISMATCH");
        if (nodes.nodes().stream()
                .anyMatch(
                        other ->
                                !other.nodeId().equals(node.nodeId())
                                        && source.sameInstance(other.opsSource())))
            throw new PreviewFailure("OPS_INSTANCE_ALREADY_LINKED");
    }

    private void requireSelected(
            PreviewNodeRepository.Node node, Input input, OpsNodeSource source) {
        requireIdentity(node, source);
        if (!input.controllerId().equals(source.controllerId())
                || !input.targetId().equals(source.targetId())
                || !input.instanceId().equals(source.instanceId())
                || !input.releaseId().equals(source.releaseId()))
            throw new PreviewFailure("OPS_INSTANCE_MISMATCH");
    }

    public static void requireBudget(PreviewBudget retained, PreviewBudget limit) {
        if (limit == null
                || retained.maxSources() > limit.maxSources()
                || retained.maxViewers() > limit.maxViewers()
                || retained.maxTranscodes() > limit.maxTranscodes()
                || retained.maxStarting() > limit.maxStarting()
                || retained.ingressKbps() > limit.ingressKbps()
                || retained.egressKbps() > limit.egressKbps()
                || retained.sourceUpperKbps() != limit.sourceUpperKbps()
                || retained.outputUpperKbps() != limit.outputUpperKbps())
            throw new PreviewFailure("NODE_BUDGET_MISMATCH");
    }

    private Review review(
            OpsSyncStrategy strategy,
            PreviewNodeRepository.Node node,
            OpsSyncStrategy.Candidate candidate) {
        String name = strategy.currentName(node);
        String previousInstallPath = strategy.currentInstallPath(node);
        String digest =
                OpsSyncStrategy.sha256Hex(
                        node.nodeId()
                                + "|"
                                + node.version()
                                + "|"
                                + candidate.source()
                                + "|"
                                + candidate.configVersion()
                                + "|"
                                + candidate.name()
                                + "|"
                                + candidate.installPath()
                                + "|"
                                + node.budget()
                                + "|"
                                + candidate.limit()
                                + "|"
                                + candidate.credentialChanged());
        return new Review(
                node.nodeId(),
                node.version(),
                node.opsSource(),
                candidate.source(),
                node.configVersion(),
                candidate.configVersion(),
                name,
                candidate.name(),
                previousInstallPath,
                candidate.installPath(),
                node.budget(),
                candidate.limit(),
                candidate.credentialChanged(),
                digest,
                Instant.now());
    }
}
