package com.streamfusion.platform.media.preview;

import com.streamfusion.platform.camera.device.service.CameraPlaybackProfiles;
import com.streamfusion.platform.camera.device.service.CameraStreamProfile;
import com.streamfusion.platform.camera.driver.spi.CameraAdapterException;
import com.streamfusion.platform.common.exception.BusinessException;
import com.streamfusion.platform.common.exception.ErrorCode;
import com.streamfusion.platform.media.preview.execution.PreviewExecutor;
import com.streamfusion.platform.media.preview.source.PreviewLocatorService;
import com.streamfusion.platform.system.auth.pojo.dto.SessionPrincipalDto;
import jakarta.annotation.PreDestroy;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import org.slf4j.MDC;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Service;

/** Owns authorized viewer leases and delegates media ownership to a preview executor. */
@Service
public class PreviewLeaseService {
    private static final Duration TTL = Duration.ofSeconds(90);
    private static final Duration CREATE_TIMEOUT = Duration.ofSeconds(18);
    private static final Duration REQUEST_TIMEOUT = Duration.ofSeconds(10);
    private final PreviewAuthorization authorization;
    private final CameraPlaybackProfiles playbackProfiles;
    private final PreviewLocatorService locators;
    private final PreviewExecutor executor;
    private final Clock clock;
    private final PreviewProperties limits;
    private final java.util.concurrent.Semaphore starts =
            new java.util.concurrent.Semaphore(4, true);
    private final Object guard = new Object();
    private final Map<String, Lease> leases = new HashMap<>();
    private final PreviewCreateRequests requests = new PreviewCreateRequests();
    private final PreviewLeaseCleanupCoordinator cleanupCoordinator;

    public PreviewLeaseService(
            PreviewAuthorization authorization,
            CameraPlaybackProfiles playbackProfiles,
            PreviewLocatorService locators,
            PreviewExecutor executor,
            Clock clock,
            PreviewProperties limits) {
        this.authorization = authorization;
        this.playbackProfiles = playbackProfiles;
        this.locators = locators;
        this.executor = executor;
        this.clock = clock;
        this.limits = limits;
        this.cleanupCoordinator =
                new PreviewLeaseCleanupCoordinator(
                        authorization,
                        executor,
                        clock,
                        guard,
                        leases,
                        requests,
                        this::requireEnabled);
    }

    public PreviewModels.LeaseView create(PreviewModels.CreateLease input) {
        long cameraId = PreviewCreateRequests.channelId(input);
        var owner = authorization.principal(cameraId);
        var key = PreviewCreateRequests.key(owner.getUserId(), input);
        Lease lease;
        PreviewCreateRequests.Entry entry;
        synchronized (guard) {
            requests.removeExpired(clock, leases.keySet());
            entry = existingRequest(key, input);
        }
        if (entry != null) return replay(entry);
        int limit = executor.sessionLimit(limits.maxSessions());
        synchronized (guard) {
            entry = existingRequest(key, input);
            if (entry == null) {
                if (leases.size() >= limit)
                    throw BusinessException.error(ErrorCode.RATE_LIMITED)
                            .diagnosed("PREVIEW_CAPACITY_EXCEEDED");
                requests.requireCapacity();
                String id = UUID.randomUUID().toString();
                lease = new Lease(id, owner, cameraId, input, now().plus(TTL), MDC.get("traceId"));
                leases.put(id, lease);
                entry = requests.add(key, input, lease);
            } else lease = null;
        }
        if (lease == null) return replay(entry);
        try {
            var result = initialize(lease);
            entry.complete(result);
            return result;
        } catch (BusinessException ex) {
            closeLater(lease);
            entry.fail(ex);
            throw ex;
        } catch (RuntimeException ex) {
            String reason =
                    ex instanceof PreviewFailure failure ? failure.reason() : "PREVIEW_UNAVAILABLE";
            if (ex instanceof PreviewFailure failure && failure.isZlmRejection()) {
                cleanupCoordinator.releaseRejectedOpen(lease);
            } else {
                closeLater(lease);
            }
            var result =
                    PreviewModels.LeaseView.unavailable(
                            input.channelId(),
                            lease.profileId == null
                                    ? input.streamProfileId()
                                    : lease.profileId.toString(),
                            reason);
            entry.complete(result);
            return result;
        }
    }

    private PreviewCreateRequests.Entry existingRequest(
            PreviewCreateRequests.Key key, PreviewModels.CreateLease input) {
        if (cleanupCoordinator.isShuttingDown()) throw new PreviewFailure("PREVIEW_UNAVAILABLE");
        return requests.find(key, input);
    }

    private PreviewModels.LeaseView replay(PreviewCreateRequests.Entry entry) {
        var result = entry.await();
        if (result.leaseId() == null) return result;
        var active = owned(result.leaseId());
        requireEnabled(active);
        synchronized (active) {
            checkReady(active);
            return view(active);
        }
    }

    public record SessionUsage(int maxSessions, int occupiedSessions, int closingSessions) {}

    /** Aggregate for callers that have already authorized the relevant management section. */
    public SessionUsage sessionUsage() {
        int occupied;
        int closing;
        java.util.Set<String> activeLeaseIds;
        synchronized (guard) {
            occupied = leases.size();
            activeLeaseIds = java.util.Set.copyOf(leases.keySet());
            // closing is volatile: do not acquire lease monitors while holding guard.
            closing = (int) leases.values().stream().filter(lease -> lease.closing).count();
        }
        int retained = executor.retainedViewers(activeLeaseIds);
        return new SessionUsage(
                executor.sessionLimit(limits.maxSessions()),
                occupied + retained,
                closing + retained);
    }

    public PreviewModels.Capacity capacity() {
        authorization.capacity();
        var sessions = sessionUsage();
        Integer occupiedTranscodes;
        try {
            occupiedTranscodes = executor.occupiedTranscodes();
        } catch (PreviewFailure unavailable) {
            occupiedTranscodes = null;
        }
        return new PreviewModels.Capacity(
                sessions.maxSessions(),
                sessions.occupiedSessions(),
                sessions.closingSessions(),
                executor.transcodeLimit(limits.maxTranscodes()),
                occupiedTranscodes,
                occupiedTranscodes != null,
                now());
    }

    private PreviewModels.LeaseView initialize(Lease lease) {
        var deadline = lease.createDeadline;
        beginOperation(lease, deadline);
        boolean acquired = false;
        try {
            while (!acquired) {
                checkActive(lease, deadline);
                acquired =
                        starts.tryAcquire(
                                Math.min(100, deadline.remaining().toMillis()),
                                TimeUnit.MILLISECONDS);
            }
            return initialize(lease, deadline);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new PreviewFailure("CANCELLED");
        } finally {
            if (acquired) starts.release();
            endOperation(lease, deadline);
        }
    }

    private PreviewModels.LeaseView initialize(Lease lease, PreviewDeadline deadline) {
        deadline.check();
        executor.requireRecovered();
        CameraStreamProfile profile;
        try {
            profile =
                    playbackProfiles.select(
                            lease.cameraId, lease.input.streamProfileId(), lease.input.usage());
        } catch (CameraAdapterException ex) {
            throw new PreviewFailure(ex.reasonCode());
        }
        if (profile == null) throw new PreviewFailure("PROFILE_NOT_FOUND");
        lease.profileId = profile.id();
        if (!profile.enabled()) throw new PreviewFailure("PROFILE_DISABLED");
        authorization.request(lease.owner, lease.cameraId);
        var source = new PreviewExecutor.SourceKey(profile.id(), locators.connectionKey(profile));
        lease.connectionKey = source.connectionKey();
        executor.prepare(lease.id, source, lease.input.videoCodecs(), deadline);
        executor.attachSource(
                lease.id,
                source,
                () ->
                        locators.resolve(
                                        profile,
                                        source.connectionKey(),
                                        () -> {
                                            checkActive(lease, deadline);
                                            authorization.request(lease.owner, lease.cameraId);
                                        },
                                        deadline)
                                .uri(),
                () -> checkActive(lease, deadline),
                deadline);
        checkUpstream(lease, deadline);
        checkActive(lease, deadline);
        authorization.request(lease.owner, lease.cameraId);
        requireEnabled(lease);
        var playback =
                executor.start(
                        lease.id,
                        lease.input.videoCodecs(),
                        () -> checkActive(lease, deadline),
                        deadline);
        deadline.check();
        authorization.request(lease.owner, lease.cameraId);
        requireEnabled(lease);
        synchronized (lease) {
            checkActive(lease, deadline);
            lease.codec = playback.codec();
            lease.transcoded = playback.transcoded();
            executor.confirmReady(lease.id, deadline);
            lease.ready = true;
            lease.expiresAt = now().plus(TTL);
            return view(lease);
        }
    }

    public PreviewModels.LeaseView renew(String id) {
        var lease = owned(id);
        requireEnabled(lease);
        var deadline = PreviewDeadline.after(REQUEST_TIMEOUT);
        beginOperation(lease, deadline);
        try {
            checkUpstream(lease, deadline);
            executor.renew(lease.id, deadline);
            try {
                authorization.request(lease.owner, lease.cameraId);
                requireEnabled(lease);
                synchronized (lease) {
                    checkActive(lease, deadline);
                    checkReady(lease);
                    lease.expiresAt = now().plus(TTL);
                    return view(lease);
                }
            } catch (RuntimeException ex) {
                // Execution may already have extended its viewer; release it if commit is invalid.
                closeLater(lease);
                throw ex;
            }
        } finally {
            endOperation(lease, deadline);
        }
    }

    private void checkUpstream(Lease lease, PreviewDeadline deadline) {
        var missing = executor.missingSourceViewers(lease.id, deadline);
        if (missing.isEmpty()) return;
        List<Lease> affected;
        synchronized (guard) {
            affected =
                    missing.stream().map(leases::get).filter(java.util.Objects::nonNull).toList();
        }
        affected.forEach(this::closeLater);
        throw new PreviewFailure("MEDIA_NOT_READY");
    }

    public PreviewModels.Answer answer(String id, PreviewModels.Offer offer) {
        if (offer == null
                || offer.sdp() == null
                || offer.sdp().length() > 65536
                || !offer.sdp().startsWith("v=0"))
            throw BusinessException.error(ErrorCode.VALIDATION_ERROR);
        var lease = owned(id);
        requireEnabled(lease);
        var deadline = PreviewDeadline.after(REQUEST_TIMEOUT);
        synchronized (lease) {
            checkReady(lease);
            if (lease.signalled || lease.signalling)
                throw new PreviewFailure("SIGNAL_ALREADY_CREATED");
            beginOperation(lease, deadline);
            lease.signalling = true;
        }
        try {
            checkUpstream(lease, deadline);
            var answer = executor.answer(lease.id, offer.sdp(), deadline);
            authorization.request(lease.owner, lease.cameraId);
            requireEnabled(lease);
            synchronized (lease) {
                checkActive(lease, deadline);
                lease.signalled = true;
            }
            return answer;
        } catch (RuntimeException ex) {
            closeLater(lease);
            throw ex;
        } finally {
            synchronized (lease) {
                lease.signalling = false;
            }
            endOperation(lease, deadline);
        }
    }

    public PreviewModels.Stats stats(String id) {
        var lease = owned(id);
        requireEnabled(lease);
        var deadline = PreviewDeadline.after(REQUEST_TIMEOUT);
        synchronized (lease) {
            checkReady(lease);
        }
        beginOperation(lease, deadline);
        try {
            var result = executor.stats(lease.id, deadline);
            if (!"READY".equals(result.state())) checkUpstream(lease, deadline);
            authorization.request(lease.owner, lease.cameraId);
            checkActive(lease, deadline);
            return result;
        } catch (RuntimeException ex) {
            if (ex instanceof BusinessException
                    || ex instanceof PreviewFailure failure
                            && Set.of("PREVIEW_TIMEOUT", "CANCELLED", "LEASE_EXPIRED")
                                    .contains(failure.reason())) closeLater(lease);
            throw ex;
        } finally {
            endOperation(lease, deadline);
        }
    }

    public void delete(String id) {
        var lease = find(id);
        if (lease == null) return;
        authorizeOwner(lease);
        release(lease, true);
        if (!lease.cleanupComplete) throw new PreviewFailure("CLEANUP_PENDING");
    }

    private Lease owned(String id) {
        var lease = require(id);
        authorizeOwner(lease);
        return lease;
    }

    private void authorizeOwner(Lease lease) {
        try {
            authorization.request(lease.owner, lease.cameraId);
        } catch (RuntimeException ex) {
            // A different caller cannot terminate an owner's stream; revoked owners are reaped.
            if (!(ex instanceof PreviewFailure)) closeLater(lease);
            throw ex;
        }
    }

    private Lease require(String id) {
        var value = find(id);
        if (value == null || !now().isBefore(value.expiresAt) || value.closing)
            throw BusinessException.error(ErrorCode.NOT_FOUND);
        return value;
    }

    private Lease find(String id) {
        if (id == null || !id.matches("[0-9a-f-]{36}"))
            throw BusinessException.error(ErrorCode.NOT_FOUND);
        synchronized (guard) {
            return leases.get(id);
        }
    }

    private void checkReady(Lease lease) {
        if (!lease.ready || lease.closing || !now().isBefore(lease.expiresAt))
            throw new PreviewFailure("LEASE_EXPIRED");
    }

    private void requireEnabled(Lease lease) {
        var profile = playbackProfiles.enabled(lease.cameraId, lease.profileId);
        if (profile == null) {
            closeLater(lease);
            throw new PreviewFailure("CAMERA_DISABLED");
        }
        try {
            if (lease.connectionKey != null
                    && !lease.connectionKey.equals(locators.connectionKey(profile)))
                throw new PreviewFailure("CONFIGURATION_CHANGED");
            executor.requireCurrent(lease.id);
        } catch (RuntimeException failure) {
            closeLater(lease);
            throw failure;
        }
    }

    private PreviewModels.LeaseView view(Lease lease) {
        return new PreviewModels.LeaseView(
                lease.id,
                Long.toString(lease.cameraId),
                lease.profileId.toString(),
                "READY",
                null,
                lease.expiresAt,
                lease.codec,
                lease.transcoded);
    }

    private Instant now() {
        return clock.instant();
    }

    private void release(Lease lease) {
        cleanupCoordinator.release(lease, false);
    }

    private void release(Lease lease, boolean manual) {
        cleanupCoordinator.release(lease, manual);
    }

    private void closeLater(Lease lease) {
        cleanupCoordinator.closeLater(lease);
    }

    private void beginOperation(Lease lease, PreviewDeadline deadline) {
        synchronized (lease) {
            checkActive(lease, deadline);
            lease.operations.add(deadline);
        }
    }

    private void endOperation(Lease lease, PreviewDeadline deadline) {
        boolean cleanup;
        synchronized (lease) {
            lease.operations.remove(deadline);
            cleanup = lease.closing && lease.operations.isEmpty();
        }
        if (cleanup) {
            if (cleanupCoordinator.isShuttingDown()) release(lease);
            else cleanupCoordinator.queueCleanup(lease);
        }
    }

    private void checkActive(Lease lease, PreviewDeadline deadline) {
        deadline.check();
        synchronized (lease) {
            if (lease.closing || !now().isBefore(lease.expiresAt))
                throw new PreviewFailure("LEASE_EXPIRED");
        }
    }

    void reap() {
        cleanupCoordinator.sweep(false);
    }

    @EventListener(ApplicationReadyEvent.class)
    public void ready(ApplicationReadyEvent event) {
        cleanupCoordinator.ready(event);
    }

    void reconcile() {
        cleanupCoordinator.reconcile();
    }

    @PreDestroy
    public void close() {
        cleanupCoordinator.close();
    }

    static final class Lease {
        final String id;
        final SessionPrincipalDto owner;
        final long cameraId;
        final PreviewModels.CreateLease input;
        final String traceId;
        volatile Instant expiresAt;
        volatile Long profileId;
        volatile String connectionKey;
        volatile boolean ready;
        volatile boolean closing;
        boolean signalled;
        boolean signalling;
        boolean transcoded;
        String codec;
        volatile int cleanupAttempts;
        boolean cleanupRunning;
        volatile boolean cleanupComplete;
        volatile Instant nextCleanupAt;
        final AtomicBoolean cleanupQueued = new AtomicBoolean();
        final Set<PreviewDeadline> operations = new HashSet<>();
        final PreviewDeadline createDeadline = PreviewDeadline.after(CREATE_TIMEOUT);

        Lease(
                String id,
                SessionPrincipalDto owner,
                long cameraId,
                PreviewModels.CreateLease input,
                Instant expiresAt,
                String traceId) {
            this.id = id;
            this.owner = owner;
            this.cameraId = cameraId;
            this.input = input;
            this.expiresAt = expiresAt;
            this.traceId = traceId;
        }
    }
}
