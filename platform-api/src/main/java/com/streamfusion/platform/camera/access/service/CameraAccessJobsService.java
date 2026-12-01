package com.streamfusion.platform.camera.access.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.baomidou.mybatisplus.core.incrementer.IdentifierGenerator;
import com.streamfusion.platform.audit.pojo.dto.AuditContextDto;
import com.streamfusion.platform.camera.access.catalog.CameraPlatformOptions;
import com.streamfusion.platform.camera.access.entity.CameraAccessJobEntity;
import com.streamfusion.platform.camera.access.mapper.CameraAccessJobMapper;
import com.streamfusion.platform.camera.access.model.CameraConnection;
import com.streamfusion.platform.camera.access.model.CameraScanRequest;
import com.streamfusion.platform.camera.access.model.ImportSelection;
import com.streamfusion.platform.camera.config.CameraProperties;
import com.streamfusion.platform.camera.driver.registry.CameraAccessAdapterRegistry;
import com.streamfusion.platform.camera.driver.spi.CameraAccessCatalog;
import com.streamfusion.platform.camera.driver.spi.CameraAdapterException;
import com.streamfusion.platform.camera.request.CameraRequestKey;
import com.streamfusion.platform.camera.scope.CameraAccessService;
import com.streamfusion.platform.camera.source.CameraCryptoService;
import com.streamfusion.platform.camera.source.CameraSourceRules;
import com.streamfusion.platform.camera.source.mapper.CameraSourceMapper;
import com.streamfusion.platform.common.exception.BusinessException;
import com.streamfusion.platform.common.exception.ErrorCode;
import com.streamfusion.platform.common.util.PlatformTime;
import com.streamfusion.platform.common.validation.DecimalInput;
import com.streamfusion.platform.common.validation.VersionCounter;
import com.streamfusion.platform.system.access.service.AccessWriteLock;
import java.security.MessageDigest;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import lombok.RequiredArgsConstructor;
import org.slf4j.MDC;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

/**
 * Short transactions own durable tickets. Discovery networking is performed outside this service.
 */
@Service
@RequiredArgsConstructor
public class CameraAccessJobsService {
    private static final Set<String> ACTIVE = Set.of("QUEUED", "RUNNING");
    private final CameraAccessJobMapper jobs;
    private final CameraSourceMapper sources;
    private final AccessWriteLock coordination;
    private final CameraAccessService access;
    private final CameraCryptoService crypto;
    private final CameraProperties properties;
    private final CameraConnectionRules connections;
    private final CameraAccessAdapterRegistry adapters;
    private final CameraNetworkScan scans;
    private final CameraAccessImportService imports;
    private final CameraAccessImportPlanner importPlanner;
    private final CameraJobActor actors;
    private final CameraAccessJobCodec codec;
    private final IdentifierGenerator ids;
    private final Clock clock;

    public record Payload(
            String sessionId,
            CameraConnection connection,
            CameraAccessCatalog catalog,
            CameraNetworkScan.Plan scan,
            CameraNetworkScan.Result scanResult,
            BulkControl bulk) {
        public Payload(
                String sessionId,
                CameraConnection connection,
                CameraAccessCatalog catalog,
                CameraNetworkScan.Plan scan,
                CameraNetworkScan.Result scanResult) {
            this(sessionId, connection, catalog, scan, scanResult, null);
        }

        public Payload(String sessionId, CameraConnection connection, CameraAccessCatalog catalog) {
            this(sessionId, connection, catalog, null, null);
        }

        @Override
        public String toString() {
            return "Payload[redacted]";
        }
    }

    public record BulkControl(
            Long groupId, String scopeFingerprint, String sourceIp, String clientSummary) {}

    public record Work(long id, long version, long userId, String traceId, Payload payload) {
        @Override
        public String toString() {
            return "Work[id=" + id + "]";
        }
    }

    public Map<String, Object> options() {
        access.requireSuper(access.readActor());
        boolean ready = crypto.ready() && !properties.getNetworkPolicies().isEmpty();
        return Map.of(
                "ready",
                ready,
                "methods",
                adapters.methods(),
                "adapters",
                adapters.descriptors(),
                "platformPresets",
                CameraPlatformOptions.list(adapters),
                "networkPolicies",
                properties.networkPolicyOptions(),
                "diagnostics",
                ready ? List.of() : List.of("ACCESS_SERVICE_NOT_CONFIGURED"));
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public Map<String, Object> create(String requestId, CameraConnection input, String sessionId) {
        return createInternal(requestId, input, sessionId, false);
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public Map<String, Object> createScan(CameraScanRequest input, String sessionId) {
        if (input == null) throw CameraSourceRules.invalid();
        return createInternal(input.clientRequestId(), input, sessionId, true);
    }

    private Map<String, Object> createInternal(
            String requestId, Object input, String sessionId, boolean scanning) {
        var actor = access.lockActor();
        access.requireSuper(actor);
        requestTime(requestId, false);
        var existing =
                jobs.selectList(
                        new LambdaQueryWrapper<CameraAccessJobEntity>()
                                .eq(CameraAccessJobEntity::getActorUserId, actor.userId())
                                .eq(CameraAccessJobEntity::getClientRequestId, requestId));
        for (var job : existing) {
            if (!sameSession(job, sessionId)) continue;
            if (!MessageDigest.isEqual(
                    job.getRequestFingerprint(),
                    crypto.digest(job.getDigestKeyId(), "access-request", input)))
                throw error(ErrorCode.CONFLICT);
            expire(job);
            if ("EXPIRED".equals(job.getStatus())) throw error(ErrorCode.CONFLICT);
            return view(job);
        }
        requestTime(requestId, true);
        requireSubmissionRate(actor.userId());
        CameraConnection connection =
                scanning
                        ? null
                        : connections.normalize(
                                imports.resolveConnection((CameraConnection) input));
        CameraNetworkScan.Plan scan = scanning ? scans.prepare((CameraScanRequest) input) : null;
        var job = new CameraAccessJobEntity();
        job.setId(ids.nextId(job).longValue());
        job.setActorUserId(actor.userId());
        job.setDigestKeyId(crypto.activeKeyId());
        job.setActorSessionDigest(crypto.digest(job.getDigestKeyId(), "session", sessionId));
        job.setClientRequestId(requestId);
        job.setRequestFingerprint(crypto.digest(job.getDigestKeyId(), "access-request", input));
        job.setStatus("QUEUED");
        job.setMethod(scanning ? "SCAN" : connection.method());
        job.setJobKind(scanning ? "SCAN" : "CATALOG");
        job.setVersion(0L);
        job.setSourceId(
                connection == null || connection.sourceId() == null
                        ? null
                        : DecimalInput.id(connection.sourceId(), "sourceId"));
        job.setOriginTraceId(MDC.get("traceId"));
        job.setCreatedAt(now());
        job.setUpdatedAt(now());
        job.setExpiresAt(now().plusMinutes(15));
        encrypt(job, new Payload(sessionId, connection, null, scan, null));
        jobs.insert(job);
        return view(job);
    }

    private void requireSubmissionRate(long actorUserId) {
        LocalDateTime current = now();
        long recent =
                jobs.selectCount(
                        new LambdaQueryWrapper<CameraAccessJobEntity>()
                                .eq(CameraAccessJobEntity::getActorUserId, actorUserId)
                                .ge(CameraAccessJobEntity::getCreatedAt, current.minusMinutes(1)));
        long pending =
                jobs.selectCount(
                        new LambdaQueryWrapper<CameraAccessJobEntity>()
                                .eq(CameraAccessJobEntity::getActorUserId, actorUserId)
                                .in(CameraAccessJobEntity::getStatus, ACTIVE)
                                .gt(CameraAccessJobEntity::getExpiresAt, current));
        long all =
                jobs.selectCount(
                        new LambdaQueryWrapper<CameraAccessJobEntity>()
                                .in(CameraAccessJobEntity::getStatus, ACTIVE)
                                .gt(CameraAccessJobEntity::getExpiresAt, current));
        long globalRecent =
                jobs.selectCount(
                        new LambdaQueryWrapper<CameraAccessJobEntity>()
                                .ge(CameraAccessJobEntity::getCreatedAt, current.minusMinutes(1)));
        if (recent >= 10 || pending >= 4 || all >= 20 || globalRecent >= 20)
            throw error(ErrorCode.RATE_LIMITED);
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public Map<String, Object> read(String id, String sessionId) {
        var actor = access.lockActor();
        access.requireSuper(actor);
        var job = owned(id, sessionId, actor.userId());
        expire(job);
        return view(job);
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public Map<String, Object> cancel(String id, String sessionId) {
        var actor = access.lockActor();
        access.requireSuper(actor);
        var job = owned(id, sessionId, actor.userId());
        expire(job);
        if (!("BULK_IMPORT".equals(job.getJobKind()) && !ACTIVE.contains(job.getStatus()))
                && !Set.of("CANCELLED", "EXPIRED").contains(job.getStatus())
                && job.getResultSummary() == null) {
            job.setStatus("CANCELLED");
            job.setReasonCode("CANCELLED_BY_USER");
            advance(job);
            clearSecret(job);
        }
        return view(job);
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public Map<String, Object> preview(
            String id, String version, ImportSelection selection, String sessionId) {
        var actor = access.lockActor();
        access.requireSuper(actor);
        var job = ready(id, version, sessionId, actor.userId());
        var payload = payload(job);
        checkImportSource(payload.connection());
        return imports.preview(
                job.getId(),
                job.getVersion(),
                payload.connection(),
                payload.catalog(),
                selection,
                actor);
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public Map<String, Object> importSelected(
            String id,
            String version,
            ImportSelection selection,
            String requestId,
            String sessionId,
            AuditContextDto audit) {
        var actor = access.lockActor();
        access.requireSuper(actor);
        var job = owned(id, sessionId, actor.userId());
        expire(job);
        requestTime(requestId, false);
        var command =
                Map.of(
                        "version",
                        version,
                        "selections",
                        selection.withoutConfirmation(selection.selections()));
        byte[] fingerprint = crypto.digest(job.getDigestKeyId(), "access-import", command);
        if (job.getResultSummary() != null && !"EXPIRED".equals(job.getStatus())) {
            if (!requestId.equals(job.getImportRequestId())
                    || !MessageDigest.isEqual(fingerprint, job.getImportFingerprint()))
                throw error(ErrorCode.CONFLICT);
            return codec.result(job);
        }
        requestTime(requestId, true);
        requireReady(job, version);
        var payload = payload(job);
        checkImportSource(payload.connection());
        var result =
                imports.execute(
                        job.getId(),
                        job.getVersion(),
                        payload.connection(),
                        payload.catalog(),
                        selection,
                        actor,
                        audit);
        String safe = crypto.canonical(result);
        if (safe.length() > 131072) throw error(ErrorCode.INTERNAL_ERROR);
        job.setResultSummary(safe);
        job.setImportRequestId(requestId);
        job.setImportFingerprint(fingerprint);
        job.setSourceId(Long.parseLong(result.get("sourceId").toString()));
        advance(job);
        return result;
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public Work claim(long id) {
        coordination.acquire();
        var job = jobs.selectById(id);
        if (job == null || !"QUEUED".equals(job.getStatus())) return null;
        expire(job);
        if (!"QUEUED".equals(job.getStatus())) return null;
        Payload payload;
        try {
            payload = payload(job);
            actors.check(job.getActorUserId(), payload.sessionId());
            checkSource(payload.connection());
        } catch (CameraAdapterException ex) {
            finishFailed(job, ex.reasonCode());
            return null;
        }
        job.setStatus("RUNNING");
        advance(job);
        return new Work(
                id, job.getVersion(), job.getActorUserId(), job.getOriginTraceId(), payload);
    }

    /** The completed discovery may have been explicitly converted to a new queued import phase. */
    public boolean queued(long id) {
        var job = jobs.selectById(id);
        return job != null && "QUEUED".equals(job.getStatus());
    }

    /** Runs before each outbound protocol request; does not renew the actor's Redis session. */
    public void checkWork(Work work) {
        var current = jobs.selectById(work.id());
        if (current == null
                || current.getVersion() != work.version()
                || !"RUNNING".equals(current.getStatus())
                || !now().isBefore(current.getExpiresAt()))
            throw new CameraAdapterException("JOB_NO_LONGER_ACTIVE");
        actors.check(work.userId(), work.payload().sessionId());
        checkSource(work.payload().connection());
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public void complete(Work work, CameraAccessCatalog catalog) {
        coordination.acquire();
        checkWork(work);
        var job = jobs.selectById(work.id());
        encrypt(
                job,
                new Payload(
                        work.payload().sessionId(),
                        work.payload().connection(),
                        catalog.observedAt(clock.instant())));
        job.setStatus(catalog.complete() ? "SUCCEEDED" : "PARTIAL");
        job.setMethod(catalog.adapterType());
        advance(job);
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public void completeScan(Work work, CameraNetworkScan.Result result) {
        coordination.acquire();
        checkWork(work);
        var job = jobs.selectById(work.id());
        encrypt(
                job,
                new Payload(work.payload().sessionId(), null, null, work.payload().scan(), result));
        job.setStatus(result.complete() ? "SUCCEEDED" : "PARTIAL");
        advance(job);
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public void fail(long id, Long version, String reason) {
        coordination.acquire();
        var job = jobs.selectById(id);
        if (job == null
                || !ACTIVE.contains(job.getStatus())
                || version != null && !version.equals(job.getVersion())) return;
        finishFailed(job, reason);
    }

    /** Queue rejection cannot terminate an already claimed worker. */
    @Transactional(isolation = Isolation.READ_COMMITTED)
    public void failQueued(long id, String reason) {
        coordination.acquire();
        var job = jobs.selectById(id);
        if (job != null && "QUEUED".equals(job.getStatus())) finishFailed(job, reason);
    }

    private void finishFailed(CameraAccessJobEntity job, String reason) {
        job.setStatus("ACTOR_REVOKED".equals(reason) ? "CANCELLED" : "FAILED");
        job.setReasonCode(reason);
        advance(job);
        clearSecret(job);
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public void maintenance(boolean restarting) {
        coordination.acquire();
        if (restarting)
            jobs.update(
                    null,
                    new LambdaUpdateWrapper<CameraAccessJobEntity>()
                            .in(CameraAccessJobEntity::getStatus, ACTIVE)
                            .set(CameraAccessJobEntity::getStatus, "FAILED")
                            .set(CameraAccessJobEntity::getReasonCode, "SERVER_RESTARTED")
                            .set(CameraAccessJobEntity::getUpdatedAt, now())
                            .setSql("version=version+1")
                            .set(CameraAccessJobEntity::getSecretCiphertext, null)
                            .set(CameraAccessJobEntity::getSecretNonce, null)
                            .set(CameraAccessJobEntity::getSecretTag, null)
                            .set(CameraAccessJobEntity::getEncryptionKeyId, null));
        // Purging expiring secrets and removing old receipts use separate batches to prevent
        // starvation.
        var rows =
                jobs.selectList(
                        new LambdaQueryWrapper<CameraAccessJobEntity>()
                                .ne(CameraAccessJobEntity::getStatus, "EXPIRED")
                                .and(
                                        q ->
                                                q.ne(
                                                                CameraAccessJobEntity::getJobKind,
                                                                "BULK_IMPORT")
                                                        .or()
                                                        .in(
                                                                CameraAccessJobEntity::getStatus,
                                                                ACTIVE))
                                .le(CameraAccessJobEntity::getExpiresAt, now())
                                .orderByAsc(CameraAccessJobEntity::getExpiresAt)
                                .last("LIMIT 100"));
        rows.forEach(this::expire);
        var old =
                jobs.selectList(
                        new LambdaQueryWrapper<CameraAccessJobEntity>()
                                .select(
                                        CameraAccessJobEntity::getId,
                                        CameraAccessJobEntity::getBulkProcessedCount)
                                .lt(CameraAccessJobEntity::getExpiresAt, now().minusDays(1))
                                .orderByAsc(CameraAccessJobEntity::getExpiresAt)
                                .last("LIMIT 100"));
        // A full bulk ticket owns up to 10k child receipts. Bound the cascading work as well
        // as the number of parent rows while retaining the existing coordination lock order.
        List<Long> purge = new ArrayList<>();
        int receiptBudget = 20_000;
        for (var job : old) {
            int receiptCount =
                    job.getBulkProcessedCount() == null ? 0 : job.getBulkProcessedCount();
            if (receiptCount > receiptBudget) break;
            purge.add(job.getId());
            receiptBudget -= receiptCount;
        }
        if (!purge.isEmpty()) jobs.deleteByIds(purge);
    }

    private CameraAccessJobEntity ready(String id, String version, String sessionId, long userId) {
        var job = owned(id, sessionId, userId);
        expire(job);
        requireReady(job, version);
        return job;
    }

    void requireReady(CameraAccessJobEntity job, String version) {
        if ("SCAN".equals(job.getMethod()) || "BULK_IMPORT".equals(job.getJobKind()))
            throw CameraSourceRules.invalid();
        if (!Set.of("SUCCEEDED", "PARTIAL").contains(job.getStatus())
                || job.getResultSummary() != null) throw error(ErrorCode.CONFLICT);
        if (job.getVersion() != DecimalInput.version(version, "version"))
            throw error(ErrorCode.VERSION_CONFLICT);
    }

    CameraAccessJobEntity owned(String id, String sessionId, long userId) {
        var job = jobs.selectById(DecimalInput.id(id, "jobId"));
        if (job == null || job.getActorUserId() != userId || !sameSession(job, sessionId))
            throw error(ErrorCode.NOT_FOUND);
        return job;
    }

    private boolean sameSession(CameraAccessJobEntity job, String sessionId) {
        return MessageDigest.isEqual(
                job.getActorSessionDigest(),
                crypto.digest(job.getDigestKeyId(), "session", sessionId));
    }

    private void checkSource(CameraConnection connection) {
        if (connection == null || connection.sourceId() == null) return;
        var source = sources.selectById(DecimalInput.id(connection.sourceId(), "sourceId"));
        if (source == null
                || !Boolean.TRUE.equals(source.getEnabled())
                || source.getVersion()
                        != DecimalInput.version(connection.sourceVersion(), "sourceVersion"))
            throw new CameraAdapterException("SOURCE_CHANGED");
    }

    void checkImportSource(CameraConnection connection) {
        try {
            checkSource(connection);
        } catch (CameraAdapterException ex) {
            throw error(ErrorCode.VERSION_CONFLICT);
        }
    }

    void expire(CameraAccessJobEntity job) {
        if ("BULK_IMPORT".equals(job.getJobKind()) && !ACTIVE.contains(job.getStatus())) return;
        if (!now().isBefore(job.getExpiresAt()) && !"EXPIRED".equals(job.getStatus())) {
            job.setStatus("EXPIRED");
            job.setReasonCode(
                    "BULK_IMPORT".equals(job.getJobKind())
                            ? "IMPORT_TIME_LIMIT_REACHED"
                            : "DISCOVERY_EXPIRED");
            advance(job);
            clearSecret(job);
        }
    }

    void advance(CameraAccessJobEntity job) {
        long previous = job.getVersion();
        job.setVersion(VersionCounter.next(previous));
        job.setUpdatedAt(now());
        if (jobs.update(
                        job,
                        new LambdaUpdateWrapper<CameraAccessJobEntity>()
                                .eq(CameraAccessJobEntity::getId, job.getId())
                                .eq(CameraAccessJobEntity::getVersion, previous))
                != 1) throw error(ErrorCode.VERSION_CONFLICT);
    }

    void clearSecret(CameraAccessJobEntity job) {
        codec.clearSecret(job);
    }

    Payload payload(CameraAccessJobEntity job) {
        return codec.payload(job);
    }

    void encrypt(CameraAccessJobEntity job, Payload payload) {
        codec.encrypt(job, payload);
    }

    Map<String, Object> view(CameraAccessJobEntity job) {
        // All view entry points have already checked job ownership and current SUPER_ADMIN access.
        Payload payload = job.getSecretCiphertext() == null ? null : codec.payload(job);
        Set<String> reusableChannels =
                payload == null || payload.catalog() == null || job.getSourceId() == null
                        ? Set.of()
                        : importPlanner.reusableChannelKeys(job.getSourceId(), payload.catalog());
        return codec.view(job, payload, reusableChannels);
    }

    private void requestTime(String id, boolean fresh) {
        Instant requested = CameraRequestKey.timestamp(id);
        if (fresh) CameraRequestKey.requireFresh(requested, clock.instant());
    }

    private LocalDateTime now() {
        return PlatformTime.now(clock);
    }

    private static BusinessException error(ErrorCode code) {
        return BusinessException.error(code);
    }
}
