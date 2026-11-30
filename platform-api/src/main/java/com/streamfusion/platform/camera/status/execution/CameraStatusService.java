package com.streamfusion.platform.camera.status.execution;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.baomidou.mybatisplus.core.incrementer.DefaultIdentifierGenerator;
import com.streamfusion.platform.camera.access.adapter.CameraAdapterException;
import com.streamfusion.platform.camera.mapper.CameraChannelMapper;
import com.streamfusion.platform.camera.mapper.CameraProfileMapper;
import com.streamfusion.platform.camera.pojo.entity.CameraChannelEntity;
import com.streamfusion.platform.camera.pojo.entity.CameraProfileEntity;
import com.streamfusion.platform.camera.service.CameraAccessService;
import com.streamfusion.platform.camera.service.CameraCryptoService;
import com.streamfusion.platform.camera.service.CameraRequestKey;
import com.streamfusion.platform.camera.service.CameraRtspTargetService;
import com.streamfusion.platform.camera.status.CameraStatusLayer;
import com.streamfusion.platform.camera.status.CameraStatusProperties;
import com.streamfusion.platform.camera.status.plan.CameraStatusPlanEntity;
import com.streamfusion.platform.camera.status.plan.CameraStatusPlanMapper;
import com.streamfusion.platform.camera.status.plan.CameraStatusPlanTargetEntity;
import com.streamfusion.platform.camera.status.probe.CameraProbeResult;
import com.streamfusion.platform.camera.status.query.CameraStatusCheckVo;
import com.streamfusion.platform.common.exception.BusinessException;
import com.streamfusion.platform.common.exception.ErrorCode;
import com.streamfusion.platform.common.util.PlatformTime;
import com.streamfusion.platform.common.validation.DecimalInput;
import com.streamfusion.platform.monitor.diagnostics.DiagnosticLog;
import com.streamfusion.platform.system.access.mapper.AccessMapper;
import java.security.MessageDigest;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Supplier;
import lombok.RequiredArgsConstructor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

/** Explicit checks; no user session secret or plaintext connection is stored. */
@Service
@RequiredArgsConstructor
public class CameraStatusService {
    private static final Logger LOG = LoggerFactory.getLogger(CameraStatusService.class);
    private final CameraStatusCheckMapper checks;
    private final CameraStatusFactWriter facts;
    private final CameraChannelMapper channels;
    private final CameraProfileMapper profiles;
    private final CameraAccessService cameras;
    private final CameraCryptoService crypto;
    private final CameraRtspTargetService targets;
    private final CameraStatusWorker worker;
    private final CameraStatusProperties properties;
    private final CameraStatusExecutionGuard guard;
    private final AccessMapper coordination;
    private final PlatformTransactionManager manager;
    private final Clock clock;
    private final CameraStatusPlanMapper plans;
    private final DiagnosticLog diagnostics;
    private final Map<Long, Execution> submitted = new ConcurrentHashMap<>();

    public CameraStatusCheckVo createManual(
            String cameraId, CameraStatusCheckCommand command, String sessionId) {
        if (command == null || command.layer() == null || sessionId == null || sessionId.isEmpty())
            throw error(ErrorCode.VALIDATION_ERROR);
        long id = DecimalInput.id(cameraId, "cameraId");
        long profileId = DecimalInput.id(command.streamProfileId(), "streamProfileId");
        Instant requested = CameraRequestKey.timestamp(command.clientRequestId());
        return transaction(
                () -> {
                    var actor = cameras.lockActor();
                    cameras.requireVisible(id, actor);
                    var camera = lockCamera(id);
                    if (camera == null) throw error(ErrorCode.NOT_FOUND);
                    var input = requestInput(id, profileId, command.layer());
                    var existing = checks.byRequest(actor.userId(), command.clientRequestId());
                    if (existing != null) {
                        if (!MessageDigest.isEqual(
                                existing.getRequestFingerprint(),
                                crypto.digest(
                                        existing.getRequestKeyId(),
                                        "camera-status-request",
                                        input))) throw error(ErrorCode.CONFLICT);
                        return CameraStatusCheckVo.from(existing);
                    }
                    CameraRequestKey.requireFresh(requested, nowInstant());
                    var profile = lockProfile(id, profileId);
                    if (profile == null) throw error(ErrorCode.NOT_FOUND);
                    if (targets.effectiveLayer(profileId, command.layer()) != command.layer()
                            || command.layer() == CameraStatusLayer.UPSTREAM
                                    && targets.effectiveLayer(profileId, CameraStatusLayer.CONTROL)
                                            != CameraStatusLayer.UPSTREAM)
                        throw error(ErrorCode.CONFLICT).diagnosed("STATUS_LAYER_NOT_APPLICABLE");
                    String keyId = crypto.activeKeyId();
                    var target = targets.inspect(camera, profile, keyId, () -> {});
                    if (target.blockingReasonCode() != null)
                        throw error(ErrorCode.CONFLICT).diagnosed(target.blockingReasonCode());
                    long pending = plans.pendingRequests(now());
                    long recent =
                            checks.selectCount(
                                    new LambdaQueryWrapper<CameraStatusCheckEntity>()
                                            .eq(
                                                    CameraStatusCheckEntity::getActorUserId,
                                                    actor.userId())
                                            .isNull(CameraStatusCheckEntity::getPlanId)
                                            .ge(
                                                    CameraStatusCheckEntity::getRequestedAt,
                                                    now().minusMinutes(1)));
                    if (pending >= properties.getWorkerThreads() + properties.getQueueCapacity()
                            || recent >= 20) throw error(ErrorCode.RATE_LIMITED);
                    var check = new CameraStatusCheckEntity();
                    check.setId(DefaultIdentifierGenerator.getInstance().nextId(check).longValue());
                    check.setActorUserId(actor.userId());
                    check.setCameraId(id);
                    check.setProfileId(profileId);
                    check.setSourceId(profile.getSourceId());
                    check.setClientRequestId(command.clientRequestId());
                    check.setRequestKeyId(keyId);
                    check.setRequestFingerprint(
                            crypto.digest(keyId, "camera-status-request", input));
                    check.setSessionKeyId(keyId);
                    check.setSessionDigest(
                            crypto.digest(keyId, "camera-status-session", sessionId));
                    check.setConnectionKeyId(keyId);
                    check.setConnectionDigest(target.connectionDigest());
                    check.setLayer(command.layer().name());
                    check.setProbeKind(command.layer().probeKind());
                    check.setExecutionState("QUEUED");
                    String trace = MDC.get("traceId");
                    check.setTraceId(
                            trace != null && trace.matches("[a-f0-9]{32}")
                                    ? trace
                                    : UUID.randomUUID().toString().replace("-", ""));
                    check.setRequestedAt(now());
                    check.setUpdatedAt(check.getRequestedAt());
                    check.setDeadlineAt(
                            check.getRequestedAt()
                                    .plusNanos(properties.getExecutionTimeoutMs() * 1_000_000));
                    check.setRetainUntil(
                            check.getRequestedAt().plusDays(properties.getRetentionDays()));
                    check.setVersion(0L);
                    check.setSnapshotApplied(false);
                    checks.insert(check);
                    logCheck(check, "QUEUED", null);
                    return CameraStatusCheckVo.from(check);
                });
    }

    /** Called after the check transaction commits; no DNS or protocol exchange here. */
    public void dispatch(long id, String sessionId) {
        dispatch(id, sessionId, null);
    }

    public void dispatchBatch(List<Long> ids) {
        var pending = new ArrayList<Pending>();
        ids.forEach(id -> dispatch(id, null, pending));
        if (pending.isEmpty()) return;
        try {
            var submissions =
                    worker.trySubmitBatch(pending.stream().map(Pending::request).toList());
            for (int index = 0; index < pending.size(); index++)
                onCompletion(pending.get(index), submissions.get(index));
        } catch (RuntimeException ex) {
            for (var member : pending) {
                submitted.remove(member.check().getId(), member.execution());
                skipQueued(member.check().getId(), "WORKER_BUSY");
            }
        }
    }

    private record Pending(
            CameraStatusCheckEntity check,
            Execution execution,
            CameraStatusWorker.Request request) {}

    private void dispatch(long id, String sessionId, List<Pending> batch) {
        var check = checks.selectById(id);
        if (check == null
                || !"QUEUED".equals(check.getExecutionState())
                || check.getPlanId() == null && !guard.sameSession(check, sessionId)) return;
        var execution = new Execution(sessionId);
        if (submitted.putIfAbsent(id, execution) != null) return;
        try {
            long remaining =
                    Duration.between(nowInstant(), instant(check.getDeadlineAt())).toMillis();
            if (remaining <= 0) {
                skipQueued(id, "CHECK_EXPIRED");
                submitted.remove(id, execution);
                return;
            }
            var profile = profiles.selectById(check.getProfileId());
            var inspection =
                    targets.inspect(
                            channels.selectById(check.getCameraId()),
                            profile,
                            check.getConnectionKeyId(),
                            () -> checkWork(id, execution.claim.get(), sessionId));
            CameraRtspTargetService.requireRunnable(inspection);
            var request =
                    "UPSTREAM".equals(check.getLayer())
                            ? CameraStatusWorker.Request.upstream(
                                    id,
                                    check.getSourceId(),
                                    check.getProfileId(),
                                    check.getTraceId(),
                                    profile,
                                    Duration.ofMillis(
                                            Math.min(properties.getProbeTimeoutMs(), remaining)),
                                    () -> execution.claim.set(claim(id, sessionId)),
                                    () -> checkWork(id, execution.claim.get(), sessionId))
                            : "MEDIA".equals(check.getLayer())
                                    ? CameraStatusWorker.Request.media(
                                            id,
                                            check.getSourceId(),
                                            check.getProfileId(),
                                            check.getTraceId(),
                                            profile,
                                            Duration.ofMillis(Math.min(18_000, remaining)),
                                            () -> execution.claim.set(claim(id, sessionId)),
                                            () -> checkWork(id, execution.claim.get(), sessionId))
                                    : new CameraStatusWorker.Request(
                                            id,
                                            check.getSourceId(),
                                            check.getProfileId(),
                                            check.getTraceId(),
                                            inspection.target(),
                                            Duration.ofMillis(
                                                    Math.min(
                                                            properties.getProbeTimeoutMs(),
                                                            remaining)),
                                            () -> execution.claim.set(claim(id, sessionId)),
                                            inspection.targetResolver());
            var pending = new Pending(check, execution, request);
            if (batch != null) {
                if (!"UPSTREAM".equals(check.getLayer()) || check.getPlanId() == null)
                    throw new CameraAdapterException("STATUS_LAYER_NOT_APPLICABLE");
                batch.add(pending);
                return;
            }
            onCompletion(pending, worker.trySubmit(request));
        } catch (CameraAdapterException ex) {
            submitted.remove(id, execution);
            skipQueued(id, ex.reasonCode());
        } catch (RuntimeException ex) {
            submitted.remove(id, execution);
            skipQueued(id, "CONFIGURATION_UNAVAILABLE");
        }
    }

    private void onCompletion(Pending pending, CameraStatusWorker.Submission submission) {
        var check = pending.check();
        var execution = pending.execution();
        long id = check.getId();
        String sessionId = execution.sessionId;
        submission
                .completion()
                .whenComplete(
                        (result, failure) -> {
                            try {
                                complete(
                                        id,
                                        execution.claim.get(),
                                        sessionId,
                                        failure == null && result != null
                                                ? result
                                                : new CameraProbeResult(
                                                        CameraProbeResult.Outcome.NOT_EXECUTED,
                                                        "PROBE_UNAVAILABLE",
                                                        0,
                                                        0,
                                                        null));
                            } catch (RuntimeException ex) {
                                LOG.warn(
                                        "Camera status completion unavailable traceId={} checkId={}",
                                        check.getTraceId(),
                                        id);
                            } finally {
                                submitted.remove(id, execution);
                            }
                        });
    }

    public String claim(long id, String sessionId) {
        String token =
                transaction(
                        () -> {
                            coordination.lockSuperAdminRole();
                            var prior = checks.selectById(id);
                            if (prior == null) return null;
                            if (prior.getPlanId() != null) plans.lock(prior.getPlanId());
                            var camera = lockCamera(prior.getCameraId());
                            var profile = lockProfile(prior.getCameraId(), prior.getProfileId());
                            var check = checks.lock(id);
                            if (check == null || !"QUEUED".equals(check.getExecutionState()))
                                return null;
                            String reason = guard.invalidReason(check, camera, profile, sessionId);
                            if (reason != null) {
                                finish(
                                        check,
                                        "ACTOR_REVOKED".equals(reason) ? "CANCELLED" : "SKIPPED",
                                        reason,
                                        null);
                                return null;
                            }
                            String claim = UUID.randomUUID().toString();
                            int changed =
                                    checks.update(
                                            null,
                                            new LambdaUpdateWrapper<CameraStatusCheckEntity>()
                                                    .eq(CameraStatusCheckEntity::getId, id)
                                                    .eq(
                                                            CameraStatusCheckEntity
                                                                    ::getExecutionState,
                                                            "QUEUED")
                                                    .eq(
                                                            CameraStatusCheckEntity::getVersion,
                                                            check.getVersion())
                                                    .set(
                                                            CameraStatusCheckEntity
                                                                    ::getExecutionState,
                                                            "RUNNING")
                                                    .set(
                                                            CameraStatusCheckEntity::getClaimToken,
                                                            claim)
                                                    .set(
                                                            CameraStatusCheckEntity::getStartedAt,
                                                            now())
                                                    .set(
                                                            CameraStatusCheckEntity::getUpdatedAt,
                                                            now())
                                                    .setIncrBy(
                                                            CameraStatusCheckEntity::getVersion,
                                                            1));
                            if (changed == 1) logCheck(check, "RUNNING", null);
                            return changed == 1 ? claim : null;
                        });
        if (token == null) throw new CameraAdapterException("CHECK_NO_LONGER_ACTIVE");
        return token;
    }

    public void checkWork(long id, String claim, String sessionId) {
        var check = checks.selectById(id);
        if (check == null
                || claim == null
                || !"RUNNING".equals(check.getExecutionState())
                || !claim.equals(check.getClaimToken()))
            throw new CameraAdapterException("CHECK_NO_LONGER_ACTIVE");
        String reason =
                guard.invalidReason(
                        check,
                        channels.selectById(check.getCameraId()),
                        profiles.selectById(check.getProfileId()),
                        sessionId);
        if (reason != null) throw new CameraAdapterException(reason);
    }

    public void complete(long id, String claim, String sessionId, CameraProbeResult result) {
        transaction(
                () -> {
                    coordination.lockSuperAdminRole();
                    var prior = checks.selectById(id);
                    if (prior == null) return null;
                    if (prior.getPlanId() != null) plans.lock(prior.getPlanId());
                    var camera = lockCamera(prior.getCameraId());
                    var profile = lockProfile(prior.getCameraId(), prior.getProfileId());
                    var check = checks.lock(id);
                    if (check == null) return null;
                    if (claim == null) {
                        if ("QUEUED".equals(check.getExecutionState()))
                            finish(check, "SKIPPED", safeReason(result.reasonCode()), result);
                        return null;
                    }
                    if (!"RUNNING".equals(check.getExecutionState())
                            || !claim.equals(check.getClaimToken())) return null;
                    String reason = guard.invalidReason(check, camera, profile, sessionId);
                    if (reason != null) {
                        finish(
                                check,
                                "ACTOR_REVOKED".equals(reason)
                                        ? "CANCELLED"
                                        : "TARGET_DELETED".equals(reason)
                                                ? "INTERRUPTED"
                                                : "SKIPPED",
                                reason,
                                result);
                        return null;
                    }
                    if (result.outcome() == CameraProbeResult.Outcome.CANCELLED) {
                        finish(check, "CANCELLED", safeReason(result.reasonCode()), result);
                    } else if (result.outcome() == CameraProbeResult.Outcome.NOT_EXECUTED) {
                        finish(check, "SKIPPED", safeReason(result.reasonCode()), result);
                    } else if ("MEDIA".equals(check.getLayer())
                            && !facts.validMediaFact(check, result)) {
                        finish(check, "SKIPPED", "MEDIA_EVIDENCE_INSUFFICIENT", result);
                    } else {
                        var previous = facts.prepareObservation(check, result);
                        if (finish(check, "COMPLETED", safeReason(result.reasonCode()), result)
                                && Boolean.TRUE.equals(check.getSnapshotApplied()))
                            facts.writeSnapshot(check, previous, camera, profile);
                    }
                    return null;
                });
    }

    public boolean planActorAllowed(long userId, long cameraId) {
        return guard.planActorAllowed(userId, cameraId);
    }

    /** Called inside the scheduler's locked plan/target transaction; no session or network work. */
    public CameraStatusCheckVo createScheduled(
            CameraStatusPlanEntity plan,
            CameraStatusPlanTargetEntity target,
            LocalDateTime slot,
            boolean batchCapacityReserved) {
        return createScheduled(
                plan,
                target,
                slot,
                batchCapacityReserved,
                CameraStatusLayer.valueOf(plan.getLayer()));
    }

    public CameraStatusCheckVo createScheduledVideo(
            CameraStatusPlanEntity plan, CameraStatusPlanTargetEntity target) {
        var connection = checks.selectById(target.getLastCheckId());
        if (connection == null
                || !Objects.equals(connection.getPlanId(), plan.getId())
                || !"CONTROL".equals(connection.getLayer())
                || !"COMPLETED".equals(connection.getExecutionState())
                || !"ACCESSIBLE".equals(connection.getResultValue())) return null;
        if (!guard.scheduledAllowed(connection))
            throw new CameraAdapterException("PLAN_NO_LONGER_ACTIVE");
        return createScheduled(
                plan, target, connection.getRequestedAt(), false, CameraStatusLayer.MEDIA);
    }

    private CameraStatusCheckVo createScheduled(
            CameraStatusPlanEntity plan,
            CameraStatusPlanTargetEntity target,
            LocalDateTime slot,
            boolean batchCapacityReserved,
            CameraStatusLayer requestedLayer) {
        var camera = lockCamera(target.getChannelId());
        var profile = lockProfile(target.getChannelId(), target.getProfileId());
        if (camera == null
                || profile == null
                || !Objects.equals(camera.getDeviceId(), target.getDeviceId()))
            throw new CameraAdapterException("TARGET_DELETED");
        var layer = targets.effectiveLayer(profile.getId(), requestedLayer);
        if (requestedLayer == CameraStatusLayer.CONTROL
                && layer == CameraStatusLayer.MEDIA
                && !Boolean.TRUE.equals(plan.getCheckVideo()))
            throw new CameraAdapterException("STATUS_LAYER_NOT_APPLICABLE");
        var inspected = targets.inspect(camera, profile, target.getConnectionKeyId(), () -> {});
        if (inspected.blockingReasonCode() != null
                || inspected.connectionDigest() == null
                || !MessageDigest.isEqual(
                        target.getConnectionDigest(), inspected.connectionDigest()))
            throw new CameraAdapterException("CONFIGURATION_CHANGED");
        if (!batchCapacityReserved
                && plans.pendingRequests(now())
                        >= properties.getWorkerThreads() + properties.getQueueCapacity())
            throw new CameraAdapterException("WORKER_BUSY");
        String keyId = crypto.activeKeyId();
        var check = new CameraStatusCheckEntity();
        check.setId(DefaultIdentifierGenerator.getInstance().nextId(check).longValue());
        check.setPlanId(plan.getId());
        check.setActorUserId(plan.getActorUserId());
        check.setCameraId(target.getChannelId());
        check.setProfileId(target.getProfileId());
        check.setSourceId(profile.getSourceId());
        check.setClientRequestId(
                nowInstant().toEpochMilli()
                        + "-"
                        + UUID.nameUUIDFromBytes(
                                (plan.getId() + "/" + target.getId() + "/" + slot + "/" + layer)
                                        .getBytes(java.nio.charset.StandardCharsets.UTF_8)));
        check.setRequestKeyId(keyId);
        check.setRequestFingerprint(
                crypto.digest(
                        keyId,
                        "camera-status-request",
                        requestInput(check.getCameraId(), check.getProfileId(), layer)));
        check.setSessionKeyId(keyId);
        check.setSessionDigest(guard.planDigest(keyId, plan));
        check.setConnectionKeyId(target.getConnectionKeyId());
        check.setConnectionDigest(target.getConnectionDigest());
        check.setLayer(layer.name());
        check.setProbeKind(layer.probeKind());
        check.setExecutionState("QUEUED");
        check.setTraceId(UUID.randomUUID().toString().replace("-", ""));
        check.setRequestedAt(now());
        check.setUpdatedAt(check.getRequestedAt());
        check.setDeadlineAt(now().plusNanos(properties.getExecutionTimeoutMs() * 1_000_000));
        check.setRetainUntil(now().plusDays(properties.getRetentionDays()));
        check.setSnapshotApplied(false);
        check.setVersion(0L);
        checks.insert(check);
        logCheck(check, "QUEUED", null);
        return CameraStatusCheckVo.from(check);
    }

    private void skipQueued(long id, String reason) {
        transaction(
                () -> {
                    coordination.lockSuperAdminRole();
                    var check = checks.lock(id);
                    if (check != null && "QUEUED".equals(check.getExecutionState()))
                        finish(check, "SKIPPED", safeReason(reason), null);
                    return null;
                });
    }

    private boolean finish(
            CameraStatusCheckEntity check, String state, String reason, CameraProbeResult result) {
        check.setReasonCode(reason);
        LocalDateTime finished = now();
        boolean updated =
                checks.update(
                                null,
                                new LambdaUpdateWrapper<CameraStatusCheckEntity>()
                                        .eq(CameraStatusCheckEntity::getId, check.getId())
                                        .eq(
                                                CameraStatusCheckEntity::getExecutionState,
                                                check.getExecutionState())
                                        .eq(CameraStatusCheckEntity::getVersion, check.getVersion())
                                        .set(CameraStatusCheckEntity::getExecutionState, state)
                                        .set(CameraStatusCheckEntity::getReasonCode, reason)
                                        .set(CameraStatusCheckEntity::getClaimToken, null)
                                        .set(CameraStatusCheckEntity::getFinishedAt, finished)
                                        .set(CameraStatusCheckEntity::getUpdatedAt, finished)
                                        .set(
                                                CameraStatusCheckEntity::getDurationMs,
                                                result == null
                                                        ? null
                                                        : Math.max(0, result.durationMs()))
                                        .set(
                                                CameraStatusCheckEntity::getResultValue,
                                                check.getResultValue())
                                        .set(
                                                CameraStatusCheckEntity::getObservedAt,
                                                check.getObservedAt())
                                        .set(CameraStatusCheckEntity::getReadAt, check.getReadAt())
                                        .set(
                                                CameraStatusCheckEntity::getMediaWindowStartedAt,
                                                check.getMediaWindowStartedAt())
                                        .set(
                                                CameraStatusCheckEntity::getMediaWindowEndedAt,
                                                check.getMediaWindowEndedAt())
                                        .set(
                                                CameraStatusCheckEntity::getMediaFirstFrames,
                                                check.getMediaFirstFrames())
                                        .set(
                                                CameraStatusCheckEntity::getMediaLastFrames,
                                                check.getMediaLastFrames())
                                        .set(
                                                CameraStatusCheckEntity::getMediaSampleCount,
                                                check.getMediaSampleCount())
                                        .set(
                                                CameraStatusCheckEntity::getMediaMaxGapMs,
                                                check.getMediaMaxGapMs())
                                        .set(
                                                CameraStatusCheckEntity::getSnapshotApplied,
                                                Boolean.TRUE.equals(check.getSnapshotApplied()))
                                        .setIncrBy(CameraStatusCheckEntity::getVersion, 1))
                        == 1;
        if (updated) {
            LOG.info(
                    "Camera status check ended traceId={} checkId={} state={} reasonCode={}",
                    check.getTraceId(),
                    check.getId(),
                    state,
                    reason);
            logCheck(check, state, result == null ? null : Math.max(0, result.durationMs()));
        }
        return updated;
    }

    private void logCheck(CameraStatusCheckEntity check, String state, Long duration) {
        diagnostics.check(
                check.getTraceId(),
                check.getPlanId(),
                check.getId(),
                check.getCameraId(),
                check.getProfileId(),
                state,
                check.getResultValue(),
                check.getReasonCode(),
                duration);
    }

    public void recoverInterruptedOnStartup() {
        LocalDateTime cutoff = now();
        int recovered;
        do {
            recovered =
                    transaction(
                            () -> {
                                coordination.lockSuperAdminRole();
                                var ids = checks.activeBefore(cutoff);
                                if (ids.isEmpty()) return 0;
                                checks.update(
                                        null,
                                        new LambdaUpdateWrapper<CameraStatusCheckEntity>()
                                                .in(CameraStatusCheckEntity::getId, ids)
                                                .in(
                                                        CameraStatusCheckEntity::getExecutionState,
                                                        "QUEUED",
                                                        "RUNNING")
                                                .set(
                                                        CameraStatusCheckEntity::getExecutionState,
                                                        "INTERRUPTED")
                                                .set(
                                                        CameraStatusCheckEntity::getReasonCode,
                                                        "SERVICE_RESTARTED")
                                                .set(CameraStatusCheckEntity::getFinishedAt, now())
                                                .set(CameraStatusCheckEntity::getUpdatedAt, now())
                                                .set(CameraStatusCheckEntity::getClaimToken, null)
                                                .setIncrBy(CameraStatusCheckEntity::getVersion, 1));
                                return ids.size();
                            });
        } while (recovered == 100);
    }

    /** Small batches; no historical checks are replayed, and no state GET triggers maintenance. */
    public void maintenance() {
        for (var entry : submitted.entrySet()) {
            String claim = entry.getValue().claim.get();
            if (claim != null) {
                try {
                    checkWork(entry.getKey(), claim, entry.getValue().sessionId);
                } catch (RuntimeException ex) {
                    worker.cancel(entry.getKey());
                }
            }
        }
        for (long id : checks.expired(now())) {
            worker.cancel(id);
            transaction(
                    () -> {
                        coordination.lockSuperAdminRole();
                        var check = checks.lock(id);
                        if (check != null
                                && ("QUEUED".equals(check.getExecutionState())
                                        || "RUNNING".equals(check.getExecutionState()))
                                && !now().isBefore(check.getDeadlineAt()))
                            finish(check, "SKIPPED", "CHECK_EXPIRED", null);
                        return null;
                    });
        }
        var ids = checks.prunable(now());
        if (!ids.isEmpty())
            checks.delete(
                    new LambdaQueryWrapper<CameraStatusCheckEntity>()
                            .in(CameraStatusCheckEntity::getId, ids)
                            .notIn(CameraStatusCheckEntity::getExecutionState, "QUEUED", "RUNNING")
                            .le(CameraStatusCheckEntity::getRetainUntil, now()));
    }

    private CameraChannelEntity lockCamera(long id) {
        return channels.selectOne(
                new LambdaQueryWrapper<CameraChannelEntity>()
                        .eq(CameraChannelEntity::getId, id)
                        .last("FOR UPDATE"));
    }

    private CameraProfileEntity lockProfile(long cameraId, long profileId) {
        return profiles.selectOne(
                new LambdaQueryWrapper<CameraProfileEntity>()
                        .eq(CameraProfileEntity::getId, profileId)
                        .eq(CameraProfileEntity::getChannelId, cameraId)
                        .last("FOR UPDATE"));
    }

    private <T> T transaction(Supplier<T> action) {
        var template = new TransactionTemplate(manager);
        template.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
        return template.execute(status -> action.get());
    }

    private static Map<String, String> requestInput(
            long cameraId, long profileId, CameraStatusLayer layer) {
        return Map.of(
                "cameraId",
                Long.toString(cameraId),
                "streamProfileId",
                Long.toString(profileId),
                "layer",
                layer.name());
    }

    private Instant nowInstant() {
        return clock.instant().truncatedTo(ChronoUnit.MILLIS);
    }

    private LocalDateTime now() {
        return LocalDateTime.ofInstant(nowInstant(), PlatformTime.ZONE);
    }

    private static Instant instant(LocalDateTime value) {
        return PlatformTime.toInstant(value);
    }

    private static BusinessException error(ErrorCode code) {
        return BusinessException.error(code);
    }

    private static String safeReason(String reason) {
        return reason != null && reason.matches("[A-Z0-9_]{1,64}") ? reason : "PROBE_UNAVAILABLE";
    }

    private static final class Execution {
        private final String sessionId;
        private final AtomicReference<String> claim = new AtomicReference<>();

        private Execution(String sessionId) {
            this.sessionId = sessionId;
        }
    }
}
