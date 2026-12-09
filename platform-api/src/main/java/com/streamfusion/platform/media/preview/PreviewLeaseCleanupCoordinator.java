package com.streamfusion.platform.media.preview;

import com.streamfusion.platform.media.preview.PreviewLeaseService.Lease;
import com.streamfusion.platform.media.preview.execution.PreviewExecutor;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.boot.web.context.WebServerApplicationContext;

/** 预览租约异步回收与退避重试协调器：负责租约到期扫描、通道停用清理及停机排空。 */
final class PreviewLeaseCleanupCoordinator {
    private static final Logger LOG = LoggerFactory.getLogger(PreviewLeaseService.class);
    private static final Duration CLEANUP_TIMEOUT = Duration.ofSeconds(12);
    private static final int MAX_LEASES = 64;
    private static final int MAX_CLEANUP_ATTEMPTS = 6;

    private final PreviewAuthorization authorization;
    private final PreviewExecutor executor;
    private final Clock clock;
    private final Object guard;
    private final Map<String, Lease> leases;
    private final PreviewCreateRequests requests;
    private final Consumer<Lease> validateEnabled;
    private volatile boolean shuttingDown;
    private volatile boolean recoveryEnabled;
    private String lastRecoveryFailure;
    private final ThreadPoolExecutor cleanupWorkers =
            new ThreadPoolExecutor(
                    4,
                    4,
                    0,
                    TimeUnit.SECONDS,
                    new ArrayBlockingQueue<>(MAX_LEASES),
                    r -> {
                        var t = new Thread(r, "preview-cleanup");
                        t.setDaemon(true);
                        return t;
                    },
                    new ThreadPoolExecutor.AbortPolicy());
    private final ScheduledExecutorService reaper =
            Executors.newSingleThreadScheduledExecutor(
                    r -> {
                        var t = new Thread(r, "preview-lease-reaper");
                        t.setDaemon(true);
                        return t;
                    });

    PreviewLeaseCleanupCoordinator(
            PreviewAuthorization authorization,
            PreviewExecutor executor,
            Clock clock,
            Object guard,
            Map<String, Lease> leases,
            PreviewCreateRequests requests,
            Consumer<Lease> validateEnabled) {
        this.authorization = authorization;
        this.executor = executor;
        this.clock = clock;
        this.guard = guard;
        this.leases = leases;
        this.requests = requests;
        this.validateEnabled = validateEnabled;
        reaper.scheduleWithFixedDelay(this::reapSafely, 1, 10, TimeUnit.SECONDS);
    }

    boolean isShuttingDown() {
        return shuttingDown;
    }

    void ready(ApplicationReadyEvent event) {
        recoveryEnabled = event.getApplicationContext() instanceof WebServerApplicationContext;
    }

    void release(Lease lease, boolean manual) {
        release(lease, manual, PreviewDeadline.after(CLEANUP_TIMEOUT));
    }

    void releaseRejectedOpen(Lease lease) {
        try {
            // Finish fast cleanup before the user can retry, within the original create budget.
            release(lease, false, lease.createDeadline.within(Duration.ofSeconds(2)));
        } catch (PreviewFailure expired) {
            closeLater(lease);
        }
    }

    private void release(Lease lease, boolean manual, PreviewDeadline deadline) {
        synchronized (lease) {
            lease.closing = true;
            lease.ready = false;
            lease.operations.forEach(PreviewDeadline::cancel);
            if (!lease.operations.isEmpty()
                    || lease.cleanupComplete
                    || lease.cleanupRunning
                    || lease.nextCleanupAt != null && now().isBefore(lease.nextCleanupAt)
                    || !manual && lease.cleanupAttempts >= MAX_CLEANUP_ATTEMPTS) return;
            lease.cleanupRunning = true;
            lease.cleanupAttempts = Math.min(MAX_CLEANUP_ATTEMPTS, lease.cleanupAttempts + 1);
        }
        try {
            executor.close(lease.id, deadline);
            synchronized (lease) {
                lease.cleanupComplete = true;
            }
            synchronized (guard) {
                leases.remove(lease.id, lease);
            }
        } catch (RuntimeException ex) {
            synchronized (lease) {
                lease.nextCleanupAt = now().plusSeconds(Math.min(60, 5L << lease.cleanupAttempts));
            }
            LOG.warn(
                    "Preview cleanup pending traceId={} leaseId={} attempt={} reasonCode={}",
                    lease.traceId,
                    lease.id,
                    lease.cleanupAttempts,
                    ex instanceof PreviewFailure failure
                            ? failure.reason()
                            : "DEPENDENCY_UNAVAILABLE");
        } finally {
            synchronized (lease) {
                lease.cleanupRunning = false;
            }
        }
    }

    void closeLater(Lease lease) {
        synchronized (lease) {
            lease.closing = true;
            lease.ready = false;
            lease.operations.forEach(PreviewDeadline::cancel);
        }
        queueCleanup(lease);
    }

    void queueCleanup(Lease lease) {
        synchronized (lease) {
            if (!lease.operations.isEmpty() || lease.cleanupComplete) return;
        }
        if (!lease.cleanupQueued.compareAndSet(false, true)) return;
        try {
            cleanupWorkers.execute(
                    () -> {
                        try {
                            release(lease, false);
                        } finally {
                            lease.cleanupQueued.set(false);
                        }
                    });
        } catch (RejectedExecutionException ex) {
            lease.cleanupQueued.set(false);
        }
    }

    void sweep(boolean asynchronous) {
        List<Lease> values;
        synchronized (guard) {
            values = List.copyOf(leases.values());
            requests.removeExpired(clock, leases.keySet());
        }
        for (var lease : values) {
            if (lease.closing) {
                if (lease.cleanupAttempts < MAX_CLEANUP_ATTEMPTS
                        && (lease.nextCleanupAt == null || !now().isBefore(lease.nextCleanupAt)))
                    if (asynchronous) queueCleanup(lease);
                    else release(lease, false);
            } else if (!now().isBefore(lease.expiresAt)
                    || !authorization.stillAllowed(lease.owner, lease.cameraId)) {
                synchronized (lease) {
                    lease.closing = true;
                    lease.operations.forEach(PreviewDeadline::cancel);
                }
                if (asynchronous) queueCleanup(lease);
                else release(lease, false);
            } else if (lease.ready) {
                try {
                    validateEnabled.accept(lease);
                } catch (RuntimeException invalid) {
                    if (asynchronous) queueCleanup(lease);
                    else release(lease, false);
                }
            }
        }
    }

    void reconcile() {
        executor.reconcile(() -> shuttingDown);
    }

    void close() {
        reaper.shutdownNow();
        List<Lease> values;
        synchronized (guard) {
            shuttingDown = true;
            values = List.copyOf(leases.values());
        }
        for (var lease : values) {
            synchronized (lease) {
                lease.closing = true;
                lease.operations.forEach(PreviewDeadline::cancel);
            }
        }
        values.forEach(this::queueCleanup);
        cleanupWorkers.shutdown();
        try {
            if (!cleanupWorkers.awaitTermination(15, TimeUnit.SECONDS))
                cleanupWorkers.shutdownNow();
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            cleanupWorkers.shutdownNow();
        }
    }

    private void reapSafely() {
        try {
            if (recoveryEnabled) {
                reconcile();
                lastRecoveryFailure = null;
            }
        } catch (RuntimeException ex) {
            String reason =
                    ex instanceof PreviewFailure known ? known.reason() : "DEPENDENCY_UNAVAILABLE";
            if (!reason.equals(lastRecoveryFailure))
                LOG.warn(
                        "Preview recovery deferred traceId={} reasonCode={}",
                        "preview-recovery",
                        reason);
            lastRecoveryFailure = reason;
        }
        try {
            sweep(true);
        } catch (RuntimeException ex) {
            LOG.warn("Preview lease sweep deferred reasonCode={}", "DEPENDENCY_UNAVAILABLE");
        }
    }

    private Instant now() {
        return clock.instant();
    }
}
