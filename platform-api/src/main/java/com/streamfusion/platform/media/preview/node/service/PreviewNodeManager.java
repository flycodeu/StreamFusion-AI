package com.streamfusion.platform.media.preview.node.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.streamfusion.platform.media.preview.PreviewDeadline;
import com.streamfusion.platform.media.preview.PreviewFailure;
import com.streamfusion.platform.media.preview.PreviewProperties;
import com.streamfusion.platform.media.preview.control.PreviewBudget;
import com.streamfusion.platform.media.preview.control.PreviewControl;
import com.streamfusion.platform.media.preview.control.PreviewControlTls;
import com.streamfusion.platform.media.preview.execution.PreviewAdmissionProtection;
import com.streamfusion.platform.media.preview.node.config.PreviewNodeProperties;
import com.streamfusion.platform.media.preview.node.gateway.PreviewNodeClient;
import com.streamfusion.platform.media.preview.node.gateway.PreviewNodeConnection;
import com.streamfusion.platform.media.preview.node.ops.OpsNodeSource;
import com.streamfusion.platform.media.preview.node.repository.PreviewNodeRepository;
import com.streamfusion.platform.media.preview.node.zlm.ZlmDirectGateway;
import jakarta.annotation.PreDestroy;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

/**
 * Node configuration, registration lifecycle, and preflight checks; observation caching and status
 * assembly are delegated to dedicated package-private collaborators.
 */
@Service
public final class PreviewNodeManager {
    public record View(
            String mode,
            long version,
            String nodeId,
            String name,
            String controlUri,
            String mediaAddress,
            String desiredConfigVersion,
            String state,
            String reasonCode,
            Instant observedAt,
            PreviewControl.Snapshot observation,
            int retainedViewers,
            boolean registrationAvailable) {}

    public record Registration(
            PreviewNodeConnection connection,
            PreviewControl.Snapshot snapshot,
            Long expectedVersion,
            long checkedAt,
            long generation) {}

    public record ConnectionInput(
            String nodeId,
            String name,
            String controlUri,
            String certificateSha256,
            String mediaAddress,
            Long version) {}

    public record RegistrationOption(String nodeId, String name) {}

    public record Policy(String mode, int priority, PreviewBudget budget, long version) {}

    public record PolicyChange(
            String nodeId,
            Policy policy,
            PreviewControl.Snapshot snapshot,
            long checkedAt,
            long generation) {}

    public record NodeStatus(
            String nodeId,
            String kind,
            String name,
            String mode,
            long version,
            int priority,
            PreviewBudget budget,
            PreviewBudget.Usage usage,
            String state,
            String reasonCode,
            Instant observedAt,
            String controlUri,
            String zlmApiAddress,
            String certificateSha256,
            String mediaAddress,
            String desiredConfigVersion,
            String zlmVersion,
            ZlmDirectGateway.NetworkThreadLoad zlmLoad,
            PreviewControl.Snapshot observation,
            PreviewAdmissionProtection.Observation protection,
            OpsNodeSource opsSource) {}

    private final Set<String> maintaining = new HashSet<>();
    private final Map<String, Long> maintenanceGenerations = new HashMap<>();

    public synchronized long maintenanceGeneration(String id) {
        if (maintaining.contains(id)) throw new PreviewFailure("NODE_DRAIN_REQUIRED");
        return maintenanceGenerations.getOrDefault(id, 0L);
    }

    synchronized void beginMaintenance(String id) {
        if (!maintaining.add(id)) throw new PreviewFailure("NODE_DRAIN_REQUIRED");
    }

    synchronized void endMaintenance(String id) {
        maintaining.remove(id);
        maintenanceGenerations.merge(id, 1L, Long::sum);
    }

    public synchronized void requireGeneration(String id, long expected) {
        if (maintenanceGeneration(id) != expected)
            throw new PreviewFailure("NODE_CONFIGURATION_CHANGED");
    }

    final Set<String> localViewers = new HashSet<>();
    private final PreviewNodeRepository repository;
    private final PreviewNodeProperties properties;
    private final PreviewProperties limits;
    private final ObjectMapper json;
    private final PreviewNodeObservationCache cache;
    private final PreviewNodeViewAssembler views;

    public PreviewNodeManager(
            PreviewNodeRepository repository,
            PreviewNodeProperties properties,
            PreviewProperties limits,
            ObjectMapper json) {
        this(repository, properties, limits, json, null);
    }

    @Autowired
    public PreviewNodeManager(
            PreviewNodeRepository repository,
            PreviewNodeProperties properties,
            PreviewProperties limits,
            ObjectMapper json,
            ZlmDirectGateway zlm) {
        this.repository = repository;
        this.properties = properties;
        this.limits = limits;
        this.json = json;
        this.cache = new PreviewNodeObservationCache(json, zlm);
        this.views = new PreviewNodeViewAssembler(repository, properties, this.cache);
    }

    public PreviewNodeClient client(PreviewNodeConnection connection) {
        return cache.client(connection);
    }

    public synchronized void localPrepared(String id) {
        localViewers.add(id);
    }

    public PreviewNodeRepository.Node administrativeNode(String nodeId) {
        return nodeId == null ? repository.node() : repository.node(nodeId);
    }

    public void attachOpsSource(String nodeId, OpsNodeSource source) {
        if (source == null) return;
        var node = repository.node(nodeId);
        repository.attachOpsSource(nodeId, source, node.version());
    }

    public synchronized void localClosed(String id) {
        localViewers.remove(id);
    }

    public synchronized String mode() {
        var node = repository.node();
        return node == null ? "LOCAL" : node.mode();
    }

    public PreviewControl.Snapshot inspect(
            PreviewNodeRepository.Node node, PreviewDeadline deadline) {
        return cache.inspect(node, deadline, true);
    }

    public View check() {
        for (var node : repository.nodes()) {
            if (node.local()) continue;
            try {
                if (node.zlm() != null) {
                    inspectDirect(node);
                    cache.observeDirectLoad(node);
                } else inspect(node, PreviewDeadline.after(Duration.ofSeconds(4)));
            } catch (PreviewFailure ignored) {
            }
        }
        return view();
    }

    public PreviewControl.Snapshot cached(String nodeId) {
        return cache.cached(nodeId);
    }

    public PreviewControl.Snapshot observation(
            PreviewNodeRepository.Node node, PreviewDeadline deadline) {
        return cache.observation(node, deadline);
    }

    public void invalidate(String nodeId) {
        cache.invalidate(nodeId);
    }

    public String inspectDirect(PreviewNodeRepository.Node node) {
        return cache.inspectDirect(node);
    }

    @PreDestroy
    public void closeLoadWorkers() {
        cache.close();
    }

    public String directVersion(String nodeId) {
        return cache.directVersion(nodeId);
    }

    public ZlmDirectGateway.ListenerPorts directPorts(String nodeId) {
        return cache.directPorts(nodeId);
    }

    public Instant directPortsObservedAt(String nodeId) {
        return cache.directPortsObservedAt(nodeId);
    }

    public Instant directObservedAt(String nodeId) {
        return cache.directObservedAt(nodeId);
    }

    public Registration registration() {
        return registration((String) null);
    }

    public Registration registration(String nodeId) {
        if (properties.connectionFile().isBlank())
            throw new PreviewFailure("NODE_REGISTRATION_MISSING");
        var connection =
                PreviewNodeConnection.readAll(Path.of(properties.connectionFile()), json).stream()
                        .filter(c -> nodeId == null || c.nodeId().equals(nodeId))
                        .findFirst()
                        .orElseThrow(() -> new PreviewFailure("NODE_NOT_REGISTERED"));
        return registration(connection);
    }

    public boolean directRegistrationAvailable() {
        if (properties.credentialDirectory().isBlank()) return false;
        try {
            Path directory = Path.of(properties.credentialDirectory());
            return directory.isAbsolute()
                    && Files.isDirectory(directory, LinkOption.NOFOLLOW_LINKS);
        } catch (RuntimeException invalid) {
            return false;
        }
    }

    public Registration registration(ConnectionInput input) {
        if (!directRegistrationAvailable())
            throw new PreviewFailure("NODE_CREDENTIAL_DIRECTORY_MISSING");
        if (input == null) throw new PreviewFailure("NODE_REGISTRATION_INVALID");
        PreviewNodeConnection connection;
        try {
            if (input.nodeId() == null || !input.nodeId().matches("[A-Za-z0-9_-]{1,64}"))
                throw new IllegalArgumentException();
            Path directory = Path.of(properties.credentialDirectory()).toRealPath();
            Path token = directory.resolve(input.nodeId() + ".token");
            if (!Files.isRegularFile(token, LinkOption.NOFOLLOW_LINKS)
                    || !token.toRealPath().getParent().equals(directory))
                throw new IllegalArgumentException();
            PreviewControlTls.secret(token);
            connection =
                    new PreviewNodeConnection(
                            input.nodeId(),
                            input.name(),
                            URI.create(input.controlUri()),
                            input.certificateSha256(),
                            token,
                            input.mediaAddress());
        } catch (Exception invalid) {
            throw new PreviewFailure("NODE_REGISTRATION_INVALID");
        }
        var old = repository.node(connection.nodeId());
        if (old == null ? input.version() != null : !Objects.equals(old.version(), input.version()))
            throw new PreviewFailure("NODE_CONFIGURATION_CHANGED");
        return registration(connection);
    }

    public Registration registration(PreviewNodeConnection connection) {
        long generation = maintenanceGeneration(connection.nodeId());
        var old = repository.node(connection.nodeId());
        if (old != null && "REMOTE".equals(old.mode()))
            throw new PreviewFailure("NODE_DRAIN_REQUIRED");
        var snapshot =
                cache.inspect(
                        new PreviewNodeRepository.Node(connection, "LOCAL", null, 0),
                        PreviewDeadline.after(Duration.ofSeconds(4)),
                        false);
        requireEmpty(snapshot, true);
        return new Registration(
                connection,
                snapshot,
                old == null ? null : old.version(),
                System.currentTimeMillis(),
                generation);
    }

    public synchronized View register(Registration candidate) {
        requireGeneration(candidate.connection().nodeId(), candidate.generation());
        var old = repository.node(candidate.connection().nodeId());
        if (System.currentTimeMillis() - candidate.checkedAt() > 5000
                || old != null && old.mode().equals("REMOTE")
                || !repository.viewers(candidate.connection().nodeId()).isEmpty()
                || !Objects.equals(old == null ? null : old.version(), candidate.expectedVersion()))
            throw new PreviewFailure("NODE_DRAIN_REQUIRED");
        repository.register(
                candidate.connection(),
                candidate.snapshot().configVersion(),
                candidate.expectedVersion());
        var registered = repository.node(candidate.connection().nodeId());
        if (candidate.snapshot().budget() != null
                && !candidate.snapshot().budget().equals(registered.budget()))
            repository.policy(
                    registered.nodeId(),
                    registered.mode(),
                    registered.priority(),
                    candidate.snapshot().budget(),
                    registered.version());
        invalidate(candidate.connection().nodeId());
        return view(candidate.connection().nodeId());
    }

    public Path credential(String nodeId) {
        var node = repository.node(nodeId);
        return node == null || node.connection() == null ? null : node.connection().tokenFile();
    }

    public boolean credentialInUse(Path file) {
        return repository.nodes().stream()
                .anyMatch(n -> n.connection() != null && n.connection().tokenFile().equals(file));
    }

    public record ModeChange(
            String mode,
            long version,
            PreviewControl.Snapshot snapshot,
            long checkedAt,
            long generation) {}

    public ModeChange checkMode(String mode, long version) {
        if (repository.nodes().stream().filter(n -> !n.local()).count() > 1)
            throw new PreviewFailure("NODE_USE_PER_NODE_POLICY");
        var node = repository.node();
        if (node == null
                || node.version() != version
                || mode == null
                || !Set.of("LOCAL", "REMOTE", "DRAINING").contains(mode))
            throw new PreviewFailure("NODE_CONFIGURATION_CHANGED");
        long generation = maintenanceGeneration(node.nodeId());
        var snapshot =
                mode.equals("DRAINING")
                        ? null
                        : inspect(node, PreviewDeadline.after(Duration.ofSeconds(4)));
        return new ModeChange(mode, version, snapshot, System.currentTimeMillis(), generation);
    }

    public synchronized View changeMode(ModeChange change) {
        var node = repository.node();
        if (node == null
                || node.version() != change.version()
                || System.currentTimeMillis() - change.checkedAt() > 5000)
            throw new PreviewFailure("NODE_CONFIGURATION_CHANGED");
        requireGeneration(node.nodeId(), change.generation());
        String mode = change.mode();
        if (!node.mode().equals(mode)) {
            if (mode.equals("REMOTE")) {
                if (!localViewers.isEmpty() || !repository.viewers().isEmpty())
                    throw new PreviewFailure("NODE_DRAIN_REQUIRED");
                requireEmpty(change.snapshot());
                if (!change.snapshot().configVersion().equals(node.configVersion())
                        || change.snapshot().maxSessions() != limits.maxSessions()
                        || change.snapshot().maxTranscodes() != limits.maxTranscodes())
                    throw new PreviewFailure("NODE_CONFIGURATION_CHANGED");
            } else if (mode.equals("LOCAL")) {
                if (!repository.viewers().isEmpty())
                    throw new PreviewFailure("NODE_DRAIN_REQUIRED");
                requireEmpty(change.snapshot());
            } else if (node.mode().equals("LOCAL"))
                throw new PreviewFailure("NODE_CONFIGURATION_CHANGED");
            repository.mode(mode, change.version());
            var local = repository.node("local");
            if (local != null)
                repository.policy(
                        "local",
                        mode.equals("LOCAL") ? "REMOTE" : "LOCAL",
                        0,
                        local.budget(),
                        local.version());
        }
        return view();
    }

    public List<RegistrationOption> registrationOptions() {
        if (properties.connectionFile().isBlank()) return List.of();
        return PreviewNodeConnection.readAll(Path.of(properties.connectionFile()), json).stream()
                .map(c -> new RegistrationOption(c.nodeId(), c.name()))
                .toList();
    }

    public PolicyChange checkPolicy(String id, Policy p) {
        long generation = maintenanceGeneration(id);
        var node = repository.node(id);
        if (node == null
                || p == null
                || p.budget() == null
                || node.version() != p.version()
                || !Set.of("REMOTE", "LOCAL", "DRAINING").contains(p.mode())
                || p.priority() < 0
                || p.priority() > 10000) throw new PreviewFailure("NODE_CONFIGURATION_CHANGED");
        var observed =
                node.local() || node.zlm() != null || !p.mode().equals("REMOTE")
                        ? null
                        : inspect(node, PreviewDeadline.after(Duration.ofSeconds(4)));
        if (node.zlm() != null) {
            if (p.budget().maxTranscodes() != 0) throw new PreviewFailure("NODE_BUDGET_MISMATCH");
            if ("REMOTE".equals(p.mode())) inspectDirect(node);
        }
        if (observed != null) {
            if (!"READY".equals(observed.state())
                    || !node.configVersion().equals(observed.configVersion()))
                throw new PreviewFailure("NODE_RECONCILING");
            var b = observed.budget();
            var desired = p.budget();
            if (b == null
                    || desired.maxSources() > b.maxSources()
                    || desired.maxViewers() > b.maxViewers()
                    || desired.maxTranscodes() > b.maxTranscodes()
                    || desired.maxStarting() > b.maxStarting()
                    || desired.ingressKbps() > b.ingressKbps()
                    || desired.egressKbps() > b.egressKbps()
                    || desired.sourceUpperKbps() != b.sourceUpperKbps()
                    || desired.outputUpperKbps() != b.outputUpperKbps())
                throw new PreviewFailure("NODE_BUDGET_MISMATCH");
        }
        if (node.local()
                && (p.budget().maxViewers() > limits.maxSessions()
                        || p.budget().maxTranscodes() > limits.maxTranscodes()))
            throw new PreviewFailure("NODE_BUDGET_MISMATCH");
        return new PolicyChange(id, p, observed, System.currentTimeMillis(), generation);
    }

    public synchronized void policy(PolicyChange change) {
        requireGeneration(change.nodeId(), change.generation());
        var node = repository.node(change.nodeId());
        var p = change.policy();
        if (node == null
                || node.version() != p.version()
                || System.currentTimeMillis() - change.checkedAt() > 5000)
            throw new PreviewFailure("NODE_CONFIGURATION_CHANGED");
        if (!repository.viewers(node.nodeId()).isEmpty()
                && (node.budget().sourceUpperKbps() != p.budget().sourceUpperKbps()
                        || node.budget().outputUpperKbps() != p.budget().outputUpperKbps()))
            throw new PreviewFailure("NODE_DRAIN_REQUIRED");
        repository.policy(node.nodeId(), p.mode(), p.priority(), p.budget(), p.version());
    }

    public List<NodeStatus> statuses(PreviewScheduler scheduler) {
        return views.statuses(scheduler);
    }

    private void requireEmpty(PreviewControl.Snapshot snapshot) {
        requireEmpty(snapshot, false);
    }

    private void requireEmpty(PreviewControl.Snapshot snapshot, boolean registration) {
        if (!("READY".equals(snapshot.state())
                        || registration && "MAINTENANCE".equals(snapshot.state()))
                || !snapshot.resources().isEmpty()
                || snapshot.occupiedTranscodes() != 0)
            throw new PreviewFailure("NODE_DRAIN_REQUIRED");
    }

    public synchronized View view() {
        return views.view(null);
    }

    private View view(String nodeId) {
        return views.view(nodeId);
    }
}
