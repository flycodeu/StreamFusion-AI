package com.streamfusion.platform.media.preview.node.zlm;

import com.streamfusion.platform.audit.pojo.dto.AuditContextDto;
import com.streamfusion.platform.audit.service.AuditService;
import com.streamfusion.platform.common.exception.BusinessException;
import com.streamfusion.platform.common.exception.ErrorCode;
import com.streamfusion.platform.media.preview.PreviewFailure;
import com.streamfusion.platform.media.preview.control.PreviewBudget;
import com.streamfusion.platform.media.preview.node.config.PreviewNodeProperties;
import com.streamfusion.platform.media.preview.node.ops.OpsNodeSource;
import com.streamfusion.platform.media.preview.node.ops.OpsPreviewCatalog;
import com.streamfusion.platform.media.preview.node.repository.PreviewNodeRepository;
import com.streamfusion.platform.media.preview.node.service.PreviewNodeManager;
import com.streamfusion.platform.media.preview.node.service.PreviewScheduler;
import com.streamfusion.platform.system.access.service.AccessService;
import com.streamfusion.platform.system.access.service.AccessWriteLock;
import com.streamfusion.platform.system.auth.service.CurrentUserService;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.SecureRandom;
import java.time.Instant;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.function.Supplier;
import java.util.stream.Collectors;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Coordinates registration, policy updates, and credential rotation for dedicated ZLM HTTP
 * instances; input/readiness checks live in {@link ZlmDirectValidator}.
 */
@Service
public final class ZlmDirectService {
    public record Input(
            String name,
            String apiHost,
            int apiPort,
            String mediaAddress,
            String installPath,
            String secret,
            Integer priority,
            PreviewBudget budget) {}

    public record Policy(
            String mode, int priority, PreviewBudget budget, long version, String installPath) {}

    public record Credential(String secret, long version) {}

    public record Item(
            String nodeId,
            String name,
            String apiHost,
            int apiPort,
            String mediaAddress,
            String installPath,
            Integer rtcPort,
            Integer rtspPort,
            Instant portsObservedAt,
            String mode,
            long version,
            int priority,
            PreviewBudget budget,
            PreviewBudget.Usage usage,
            String state,
            String reasonCode,
            Instant observedAt,
            String zlmVersion) {}

    public record Listing(boolean registrationAvailable, List<Item> items) {}

    private final PreviewNodeRepository repository;
    private final PreviewNodeManager manager;
    private final PreviewScheduler scheduler;
    private final ZlmDirectCredentials credentials;
    private final ZlmDirectValidator validator;
    private final CurrentUserService current;
    private final AccessService access;
    private final AccessWriteLock coordination;
    private final AuditService audit;
    private final OpsPreviewCatalog ops;
    private final TransactionTemplate transactions;
    private final SecureRandom random = new SecureRandom();

    public ZlmDirectService(
            PreviewNodeRepository repository,
            PreviewNodeManager manager,
            PreviewScheduler scheduler,
            PreviewNodeProperties properties,
            ZlmDirectGateway gateway,
            CurrentUserService current,
            AccessService access,
            AccessWriteLock coordination,
            AuditService audit,
            OpsPreviewCatalog ops,
            PlatformTransactionManager transactions) {
        this.repository = repository;
        this.manager = manager;
        this.scheduler = scheduler;
        this.credentials = new ZlmDirectCredentials(properties);
        this.validator = new ZlmDirectValidator(repository, gateway);
        this.current = current;
        this.access = access;
        this.coordination = coordination;
        this.audit = audit;
        this.ops = ops;
        this.transactions = new TransactionTemplate(transactions);
    }

    public Listing listing() {
        administrator();
        var states =
                manager.statuses(scheduler).stream()
                        .collect(Collectors.toMap(PreviewNodeManager.NodeStatus::nodeId, s -> s));
        var items =
                repository.nodes().stream()
                        .filter(node -> node.zlm() != null)
                        .map(node -> item(node, states.get(node.nodeId())))
                        .toList();
        return new Listing(credentials.available(), items);
    }

    public void create(Input input, AuditContextDto context) {
        create(input, context, "PREVIEW_ZLM_REGISTER");
    }

    public void importFromOps(OpsPreviewCatalog.Selection selection, AuditContextDto context) {
        administrator();
        var handedOff = ops.zlmHandoff(selection);
        var instance = handedOff.connection();
        if (ops.source(instance) == null) throw new PreviewFailure("OPS_IDENTITY_REQUIRED");
        URI api = URI.create(instance.apiUrl());
        create(
                new Input(
                        instance.name(),
                        api.getHost(),
                        api.getPort(),
                        instance.mediaAddress(),
                        instance.installPath(),
                        handedOff.apiSecret(),
                        100,
                        new PreviewBudget(
                                instance.maxSources(),
                                instance.maxViewers(),
                                0,
                                4,
                                instance.maxSources() * 10240L,
                                instance.maxViewers() * 10240L,
                                8192,
                                8192)),
                context,
                "PREVIEW_ZLM_OPS_IMPORT",
                ops.source(instance));
    }

    private void create(Input input, AuditContextDto context, String action) {
        create(input, context, action, null);
    }

    private void create(Input input, AuditContextDto context, String action, OpsNodeSource source) {
        administrator();
        if (input == null) throw new PreviewFailure("ZLM_REGISTRATION_INVALID");
        String id = newNodeId();
        String secret = validator.requireSecret(input.secret());
        String installPath = validator.normalizeInstallPath(input.installPath());
        int priority = input.priority() == null ? 100 : input.priority();
        PreviewBudget budget =
                input.budget() == null ? PreviewBudget.defaults(64, 0) : input.budget();
        validator.requirePolicy(priority, budget);
        Path file = secretPath(id);
        var connection =
                validator.connection(
                        id,
                        input.name(),
                        input.apiHost(),
                        input.apiPort(),
                        input.mediaAddress(),
                        file);
        if (repository.nodes().stream()
                .anyMatch(
                        node ->
                                node.zlm() != null
                                        && node.zlm().apiUri().equals(connection.apiUri())))
            throw new PreviewFailure("NODE_ALREADY_REGISTERED");
        OpsPreviewCatalog.writeProtectedSecret(file, secret);
        try {
            // Observe candidate before committing so failed registrations never leave durable rows.
            var candidate =
                    new PreviewNodeRepository.Node(
                            null, "LOCAL", "candidate", 0, budget, priority, connection);
            manager.inspectDirect(candidate);
            String configVersion = revision();
            save(
                    action,
                    id,
                    connection.name(),
                    () -> {
                        if (repository.nodes().stream()
                                .anyMatch(
                                        node ->
                                                node.zlm() != null
                                                        && node.zlm()
                                                                .apiUri()
                                                                .equals(connection.apiUri())))
                            throw new PreviewFailure("NODE_ALREADY_REGISTERED");
                        repository.registerZlm(
                                connection, budget, priority, configVersion, installPath);
                        if (source != null) repository.attachOpsSource(id, source, 0);
                        return null;
                    },
                    context);
        } catch (RuntimeException failure) {
            manager.invalidate(id);
            if (repository.node(id) == null) discard(file);
            throw failure;
        }
    }

    public void policy(String id, Policy policy, AuditContextDto context) {
        administrator();
        var node = validator.requireNode(id);
        if (policy == null || !Set.of("LOCAL", "REMOTE", "DRAINING").contains(policy.mode()))
            throw new PreviewFailure("NODE_CONFIGURATION_CHANGED");
        validator.requirePolicy(policy.priority(), policy.budget());
        if (node.version() != policy.version())
            throw new PreviewFailure("NODE_CONFIGURATION_CHANGED");
        String previousInstallPath = repository.zlmInstallPath(id);
        String installPath =
                policy.installPath() == null
                        ? previousInstallPath
                        : validator.normalizeInstallPath(policy.installPath());
        if (!Objects.equals(installPath, previousInstallPath) && "REMOTE".equals(node.mode()))
            throw new PreviewFailure("NODE_DRAIN_REQUIRED");
        if ("REMOTE".equals(policy.mode())) {
            ops.requireCurrent(node);
            validator.requireReady(node.zlm());
        }
        save(
                "PREVIEW_ZLM_POLICY",
                id,
                node.zlm().name(),
                () -> {
                    var latest = validator.requireNode(id);
                    if (latest.version() != policy.version())
                        throw new PreviewFailure("NODE_CONFIGURATION_CHANGED");
                    if (repository.hasOwnership(id)
                            && (latest.budget().sourceUpperKbps()
                                            != policy.budget().sourceUpperKbps()
                                    || latest.budget().outputUpperKbps()
                                            != policy.budget().outputUpperKbps()))
                        throw new PreviewFailure("NODE_DRAIN_REQUIRED");
                    repository.zlmPolicy(
                            id,
                            policy.mode(),
                            policy.priority(),
                            policy.budget(),
                            null,
                            installPath,
                            policy.version());
                    return null;
                },
                context);
    }

    public void credential(String id, Credential credential, AuditContextDto context) {
        administrator();
        var node = validator.requireNode(id);
        if (node.opsSource() != null) throw new PreviewFailure("OPS_SYNC_REQUIRED");
        if (credential == null || node.version() != credential.version())
            throw new PreviewFailure("NODE_CONFIGURATION_CHANGED");
        String secret = validator.requireSecret(credential.secret());
        Path file = secretPath(id);
        var replacement =
                validator.connection(
                        id,
                        node.zlm().name(),
                        node.zlm().apiUri().getHost(),
                        node.zlm().apiUri().getPort(),
                        node.zlm().mediaAddress(),
                        file);
        OpsPreviewCatalog.writeProtectedSecret(file, secret);
        try {
            validator.requireReady(replacement);
            Path previous = node.zlm().secretFile();
            save(
                    "PREVIEW_ZLM_CREDENTIAL",
                    id,
                    node.zlm().name(),
                    () -> {
                        var latest = validator.requireNode(id);
                        if (latest.opsSource() != null)
                            throw new PreviewFailure("OPS_SYNC_REQUIRED");
                        validator.requireIdle(latest, credential.version());
                        repository.zlmCredential(id, file, revision(), credential.version());
                        return null;
                    },
                    context);
            manager.invalidate(id);
            discardOwned(previous);
        } catch (RuntimeException failure) {
            var latest = repository.node(id);
            if (latest == null || latest.zlm() == null || !file.equals(latest.zlm().secretFile()))
                discard(file);
            throw failure;
        }
    }

    public void remove(String id, long version, AuditContextDto context) {
        administrator();
        var node = validator.requireNode(id);
        Path file = node.zlm().secretFile();
        save(
                "PREVIEW_ZLM_DELETE",
                id,
                node.zlm().name(),
                () -> {
                    validator.requireIdle(validator.requireNode(id), version);
                    repository.deleteZlm(id, version);
                    return null;
                },
                context);
        manager.invalidate(id);
        discardOwned(file);
    }

    private Item item(PreviewNodeRepository.Node node, PreviewNodeManager.NodeStatus state) {
        var connection = node.zlm();
        var ports = manager.directPorts(node.nodeId());
        return new Item(
                node.nodeId(),
                connection.name(),
                connection.apiUri().getHost(),
                connection.apiUri().getPort(),
                connection.mediaAddress(),
                repository.zlmInstallPath(node.nodeId()),
                ports == null ? null : ports.rtcPort(),
                ports == null ? null : ports.rtspPort(),
                manager.directPortsObservedAt(node.nodeId()),
                node.mode(),
                node.version(),
                node.priority(),
                node.budget(),
                state.usage(),
                state.state(),
                state.reasonCode(),
                state.observedAt(),
                manager.directVersion(node.nodeId()));
    }

    private Path secretPath(String id) {
        return credentials.directory().resolve("." + id + "-" + UUID.randomUUID() + ".secret");
    }

    public ZlmDirectConnection prepareOpsConnection(
            String id, OpsPreviewCatalog.ZlmHandoff handoff) {
        var instance = handoff.connection();
        URI api = URI.create(instance.apiUrl());
        Path file = secretPath(id);
        var candidate =
                validator.connection(
                        id,
                        instance.name(),
                        api.getHost(),
                        api.getPort(),
                        instance.mediaAddress(),
                        file);
        OpsPreviewCatalog.writeProtectedSecret(file, validator.requireSecret(handoff.apiSecret()));
        try {
            validator.requireReady(candidate);
            return candidate;
        } catch (RuntimeException failure) {
            discard(file);
            throw failure;
        }
    }

    public void discardOpsCredential(Path file) {
        if (repository.nodes().stream()
                .anyMatch(n -> n.zlm() != null && n.zlm().secretFile().equals(file))) return;
        discardOwned(file);
    }

    private void discardOwned(Path path) {
        try {
            Path directory = credentials.directory();
            if (path.getParent().toRealPath().equals(directory)
                    && path.getFileName()
                            .toString()
                            .matches("\\.zlm-[a-f0-9]{16}-[a-f0-9-]{36}\\.secret"))
                Files.deleteIfExists(path);
        } catch (Exception ignored) {
            // A protected orphan can be removed by an administrator after audit.
        }
    }

    private static void discard(Path path) {
        try {
            Files.deleteIfExists(path);
        } catch (Exception ignored) {
        }
    }

    private String newNodeId() {
        byte[] bytes = new byte[8];
        random.nextBytes(bytes);
        return "zlm-" + HexFormat.of().formatHex(bytes);
    }

    private String revision() {
        byte[] bytes = new byte[32];
        random.nextBytes(bytes);
        return HexFormat.of().formatHex(bytes);
    }

    private <T> T save(
            String action, String id, String name, Supplier<T> mutation, AuditContextDto context) {
        synchronized (manager) {
            return transactions.execute(
                    status -> {
                        if (!coordination.acquire())
                            throw BusinessException.error(ErrorCode.FORBIDDEN);
                        long actor = administrator();
                        T result = mutation.get();
                        audit.record(
                                actor,
                                "PREVIEW_NODE",
                                null,
                                action,
                                "SUCCESS",
                                null,
                                context,
                                Map.of("code", id, "name", name));
                        return result;
                    });
        }
    }

    private long administrator() {
        long id = current.requireNormal().getId();
        if (!access.hasModuleAccess(id, "server") || !access.isSuperAdmin(id))
            throw BusinessException.error(ErrorCode.FORBIDDEN);
        return id;
    }
}
