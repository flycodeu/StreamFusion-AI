package com.streamfusion.platform.media.preview.node.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.streamfusion.platform.media.preview.PreviewDeadline;
import com.streamfusion.platform.media.preview.PreviewFailure;
import com.streamfusion.platform.media.preview.control.PreviewControl;
import com.streamfusion.platform.media.preview.node.gateway.PreviewNodeClient;
import com.streamfusion.platform.media.preview.node.gateway.PreviewNodeConnection;
import com.streamfusion.platform.media.preview.node.repository.PreviewNodeRepository;
import com.streamfusion.platform.media.preview.node.zlm.ZlmDirectConnection;
import com.streamfusion.platform.media.preview.node.zlm.ZlmDirectGateway;
import java.time.Duration;
import java.time.Instant;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

/** Bounded short-TTL observation caches for managed preview nodes and direct ZLM instances. */
final class PreviewNodeObservationCache {
    record Observation(PreviewControl.Snapshot snapshot, Instant at, String reason) {}

    record DirectObservation(
            String version, ZlmDirectGateway.ListenerPorts ports, Instant at, String reason) {}

    private record DirectLoad(
            ZlmDirectConnection connection,
            ZlmDirectGateway.NetworkThreadLoad load,
            Instant checkedAt) {}

    private final ObjectMapper json;
    private final ZlmDirectGateway zlm;
    private final Map<String, Observation> observations = new ConcurrentHashMap<>();
    private final Map<String, DirectObservation> directObservations = new ConcurrentHashMap<>();
    private final Map<String, DirectLoad> directLoads = new ConcurrentHashMap<>();
    private final Set<String> loadPending = new HashSet<>();
    private final Object loadLock = new Object();
    private final Map<String, Long> loadEpochs = new HashMap<>();
    private final ThreadPoolExecutor loadWorkers =
            new ThreadPoolExecutor(
                    2,
                    2,
                    0,
                    TimeUnit.SECONDS,
                    new ArrayBlockingQueue<>(16),
                    task -> {
                        var thread = new Thread(task, "preview-zlm-load");
                        thread.setDaemon(true);
                        return thread;
                    },
                    new ThreadPoolExecutor.AbortPolicy());

    PreviewNodeObservationCache(ObjectMapper json, ZlmDirectGateway zlm) {
        this.json = json;
        this.zlm = zlm;
    }

    PreviewNodeClient client(PreviewNodeConnection connection) {
        return new PreviewNodeClient(
                connection.controlUri(),
                connection.certificateSha256(),
                connection.tokenFile(),
                json);
    }

    PreviewControl.Snapshot inspect(
            PreviewNodeRepository.Node node, PreviewDeadline deadline, boolean recordObservation) {
        try (var client = client(node.connection())) {
            var value = client.get("snapshot", PreviewControl.Snapshot.class, deadline);
            if (value.protocolVersion() != 1
                    || !node.connection().nodeId().equals(value.nodeId())
                    || value.bootId() == null
                    || value.configVersion() == null
                    || value.resources() == null
                    || value.resources().size() > 64)
                throw new PreviewFailure("NODE_IDENTITY_CHANGED");
            if (recordObservation)
                observations.put(node.nodeId(), new Observation(value, Instant.now(), null));
            return value;
        } catch (PreviewFailure ex) {
            if (recordObservation)
                observations.put(node.nodeId(), new Observation(null, Instant.now(), ex.reason()));
            throw ex;
        }
    }

    PreviewControl.Snapshot cached(String nodeId) {
        var value = observations.get(nodeId);
        return value != null
                        && value.reason() == null
                        && value.at().isAfter(Instant.now().minusSeconds(15))
                ? value.snapshot()
                : null;
    }

    PreviewControl.Snapshot observation(PreviewNodeRepository.Node node, PreviewDeadline deadline) {
        var value = cached(node.nodeId());
        return value == null ? inspect(node, deadline, true) : value;
    }

    void invalidate(String nodeId) {
        observations.remove(nodeId);
        directObservations.remove(nodeId);
        synchronized (loadLock) {
            // An in-flight sample must not repopulate a cache invalidated by a connection edit.
            if (loadPending.contains(nodeId)) loadEpochs.merge(nodeId, 1L, Long::sum);
            else loadEpochs.remove(nodeId);
            directLoads.remove(nodeId);
        }
    }

    String inspectDirect(PreviewNodeRepository.Node node) {
        if (node.zlm() == null || zlm == null) throw new PreviewFailure("ZLM_UNAVAILABLE");
        try {
            var deadline = PreviewDeadline.after(Duration.ofSeconds(4));
            var ports = zlm.requireReady(node.zlm(), deadline);
            String version = zlm.version(node.zlm(), deadline);
            directObservations.put(
                    node.nodeId(), new DirectObservation(version, ports, Instant.now(), null));
            return version;
        } catch (PreviewFailure failure) {
            directObservations.put(
                    node.nodeId(),
                    new DirectObservation(null, null, Instant.now(), failure.reason()));
            throw failure;
        }
    }

    void observeDirectLoad(PreviewNodeRepository.Node node) {
        var previous = directLoads.get(node.nodeId());
        if (previous != null
                && previous.connection().equals(node.zlm())
                && previous.checkedAt().isAfter(Instant.now().minusSeconds(10))) return;
        long epoch;
        synchronized (loadLock) {
            if (!loadPending.add(node.nodeId())) return;
            epoch = loadEpochs.getOrDefault(node.nodeId(), 0L);
        }
        try {
            loadWorkers.execute(
                    () -> {
                        ZlmDirectGateway.NetworkThreadLoad load;
                        try {
                            load =
                                    zlm.networkThreadLoad(
                                            node.zlm(),
                                            PreviewDeadline.after(Duration.ofSeconds(2)));
                        } catch (RuntimeException unavailable) {
                            load = null;
                        }
                        synchronized (loadLock) {
                            if (epoch == loadEpochs.getOrDefault(node.nodeId(), 0L))
                                directLoads.put(
                                        node.nodeId(),
                                        new DirectLoad(node.zlm(), load, Instant.now()));
                            loadPending.remove(node.nodeId());
                            loadEpochs.remove(node.nodeId());
                        }
                    });
        } catch (RejectedExecutionException full) {
            synchronized (loadLock) {
                loadPending.remove(node.nodeId());
                loadEpochs.remove(node.nodeId());
            }
        }
    }

    String directVersion(String nodeId) {
        var observed = freshDirect(nodeId);
        return observed == null ? null : observed.version();
    }

    ZlmDirectGateway.ListenerPorts directPorts(String nodeId) {
        var observed = freshDirect(nodeId);
        return observed == null ? null : observed.ports();
    }

    Instant directPortsObservedAt(String nodeId) {
        var observed = freshDirect(nodeId);
        return observed == null || observed.ports() == null ? null : observed.at();
    }

    ZlmDirectGateway.NetworkThreadLoad directLoad(PreviewNodeRepository.Node node) {
        var observed = directLoads.get(node.nodeId());
        return freshDirect(node.nodeId()) == null
                        || observed == null
                        || !observed.connection().equals(node.zlm())
                        || observed.checkedAt().isBefore(Instant.now().minusSeconds(15))
                ? null
                : observed.load();
    }

    Instant directObservedAt(String nodeId) {
        var observed = directObservations.get(nodeId);
        return observed == null ? null : observed.at();
    }

    Observation rawObservation(String nodeId) {
        return observations.get(nodeId);
    }

    DirectObservation rawDirectObservation(String nodeId) {
        return directObservations.get(nodeId);
    }

    private DirectObservation freshDirect(String nodeId) {
        var observed = directObservations.get(nodeId);
        return observed == null
                        || observed.reason() != null
                        || observed.at().isBefore(Instant.now().minusSeconds(15))
                ? null
                : observed;
    }

    void close() {
        loadWorkers.shutdownNow();
    }
}
