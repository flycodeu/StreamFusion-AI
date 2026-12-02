package com.streamfusion.platform.camera.status.execution;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.streamfusion.platform.camera.status.probe.CameraProbeResult;
import com.streamfusion.platform.common.util.PlatformTime;
import com.streamfusion.platform.monitor.diagnostics.DiagnosticLog;
import com.streamfusion.platform.system.access.service.AccessWriteLock;
import java.time.Clock;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import java.util.Map;
import java.util.function.Supplier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

/** 相机状态巡检记录的状态收口、启动中断恢复、超时跳过与过期清理组件。 */
@Component
class CameraStatusCheckMaintenance {
    private static final Logger LOG = LoggerFactory.getLogger(CameraStatusService.class);

    private final CameraStatusCheckMapper checks;
    private final AccessWriteLock coordination;
    private final PlatformTransactionManager manager;
    private final DiagnosticLog diagnostics;
    private final Clock clock;

    CameraStatusCheckMaintenance(
            CameraStatusCheckMapper checks,
            AccessWriteLock coordination,
            PlatformTransactionManager manager,
            DiagnosticLog diagnostics,
            Clock clock) {
        this.checks = checks;
        this.coordination = coordination;
        this.manager = manager;
        this.diagnostics = diagnostics;
        this.clock = clock;
    }

    void skipQueued(long id, String reason) {
        transaction(
                () -> {
                    coordination.acquire();
                    var check = checks.lock(id);
                    if (check != null && "QUEUED".equals(check.getExecutionState()))
                        finish(check, "SKIPPED", safeReason(reason), null);
                    return null;
                });
    }

    boolean finish(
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

    void logCheck(CameraStatusCheckEntity check, String state, Long duration) {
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

    void recoverInterruptedOnStartup() {
        LocalDateTime cutoff = now();
        int recovered;
        do {
            recovered =
                    transaction(
                            () -> {
                                coordination.acquire();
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

    void maintain(
            Map<Long, String> submittedClaims,
            java.util.function.BiConsumer<Long, String> heartbeat,
            java.util.function.LongConsumer cancelWorker) {
        for (var entry : submittedClaims.entrySet()) {
            try {
                heartbeat.accept(entry.getKey(), entry.getValue());
            } catch (RuntimeException ex) {
                cancelWorker.accept(entry.getKey());
            }
        }
        for (long id : checks.expired(now())) {
            cancelWorker.accept(id);
            transaction(
                    () -> {
                        coordination.acquire();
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

    <T> T transaction(Supplier<T> action) {
        var template = new TransactionTemplate(manager);
        template.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
        return template.execute(status -> action.get());
    }

    LocalDateTime now() {
        return LocalDateTime.ofInstant(
                clock.instant().truncatedTo(ChronoUnit.MILLIS), PlatformTime.ZONE);
    }

    static String safeReason(String reason) {
        return reason != null && reason.matches("[A-Z0-9_]{1,64}") ? reason : "PROBE_UNAVAILABLE";
    }
}
