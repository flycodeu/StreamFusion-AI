package com.streamfusion.platform.monitor.audit.maintenance.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.streamfusion.platform.audit.mapper.AuditReadMapper;
import com.streamfusion.platform.audit.pojo.dto.AuditCriteria;
import com.streamfusion.platform.audit.service.AuditChanges;
import com.streamfusion.platform.audit.service.AuditQueryService;
import com.streamfusion.platform.audit.service.AuditService;
import com.streamfusion.platform.common.util.PlatformTime;
import com.streamfusion.platform.monitor.audit.maintenance.entity.AuditExportEntity;
import com.streamfusion.platform.monitor.audit.mapper.AuditExportMapper;
import com.streamfusion.platform.monitor.audit.mapper.AuditRetentionMapper;
import java.io.BufferedWriter;
import java.io.IOException;
import java.io.OutputStreamWriter;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import java.util.Map;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/** Lease-fenced background execution and expiration cleanup for audit export jobs. */
final class AuditExportJobRunner {
    private final AuditExportMapper jobs;
    private final AuditRetentionMapper policies;
    private final AuditReadMapper rows;
    private final AuditQueryService query;
    private final AuditChanges changes;
    private final AuditLogAccess access;
    private final AuditService audit;
    private final AuditExportStorage storage;
    private final ObjectMapper json;
    private final PlatformTransactionManager manager;
    private final Clock clock;
    private final String worker;

    AuditExportJobRunner(
            AuditExportMapper jobs,
            AuditRetentionMapper policies,
            AuditReadMapper rows,
            AuditQueryService query,
            AuditChanges changes,
            AuditLogAccess access,
            AuditService audit,
            AuditExportStorage storage,
            ObjectMapper json,
            PlatformTransactionManager manager,
            Clock clock,
            String worker) {
        this.jobs = jobs;
        this.policies = policies;
        this.rows = rows;
        this.query = query;
        this.changes = changes;
        this.access = access;
        this.audit = audit;
        this.storage = storage;
        this.json = json;
        this.manager = manager;
        this.clock = clock;
        this.worker = worker;
    }

    boolean workOne() {
        var tx = new TransactionTemplate(manager);
        var job =
                tx.execute(
                        s -> {
                            policies.lock();
                            jobs.expireLeases(now());
                            var row = jobs.next(storage.key(), now());
                            if (row == null) return null;
                            row.setState("RUNNING");
                            row.setWorkerId(worker);
                            row.setStartedAt(now());
                            row.setLeaseUntil(now().plusMinutes(2));
                            jobs.updateById(row);
                            return row;
                        });
        if (job == null) return false;
        try {
            if (!access.exportAllowed(job.getActorId()))
                throw new ExportFailure("EXPORT_PERMISSION_REVOKED");
            var criteria = json.readValue(job.getFilterJson(), AuditCriteria.class);
            long deadline = System.nanoTime() + Duration.ofMinutes(10).toNanos();
            int count = 0;
            LocalDateTime afterTime = null;
            Long afterId = null;
            try (var output =
                    new BufferedWriter(
                            new OutputStreamWriter(
                                    storage.create(job.getId()), StandardCharsets.UTF_8),
                            16384)) {
                AuditExportFormatter.writeHeader(output, job.getFormat());
                while (job.getUpperId() != null) {
                    if (Thread.currentThread().isInterrupted() || System.nanoTime() > deadline)
                        throw new ExportFailure("EXPORT_TIMEOUT");
                    if (!access.exportAllowed(job.getActorId()))
                        throw new ExportFailure("EXPORT_PERMISSION_REVOKED");
                    if (!heartbeat(job.getId(), count)) throw new ExportFailure("EXPORT_CANCELLED");
                    var batch =
                            rows.exportBatch(
                                    criteria,
                                    job.getUpperTime(),
                                    job.getUpperId(),
                                    afterTime,
                                    afterId);
                    if (batch.isEmpty()) break;
                    if (count + batch.size() > 100000) throw new ExportFailure("EXPORT_ROW_LIMIT");
                    if (batch.stream().anyMatch(r -> Boolean.TRUE.equals(r.getExportOversize())))
                        throw new ExportFailure("EXPORT_ROW_TOO_LARGE");
                    var entries = query.entries(batch);
                    for (int i = 0; i < batch.size(); i++) {
                        var selected = changes.read(batch.get(i).getChanges()).fields();
                        AuditExportFormatter.writeRow(
                                output, job.getFormat(), json, entries.get(i), selected);
                    }
                    count += batch.size();
                    var last = batch.getLast();
                    afterTime = last.getCreatedAt();
                    afterId = last.getId();
                    Thread.sleep(10);
                }
            }
            int completed = count;
            tx.executeWithoutResult(
                    s -> {
                        policies.lock();
                        var row = jobs.selectById(job.getId());
                        if (!running(row)) throw new ExportFailure("EXPORT_CANCELLED");
                        if (!access.exportAllowed(row.getActorId()))
                            throw new ExportFailure("EXPORT_PERMISSION_REVOKED");
                        try {
                            row.setFileBytes(storage.publish(row.getId()));
                        } catch (IOException ex) {
                            throw new ExportFailure("EXPORT_IO_ERROR");
                        }
                        row.setRowCount(completed);
                        row.setState("COMPLETED");
                        row.setFinishedAt(now());
                        row.setLeaseUntil(null);
                        jobs.updateById(row);
                        audit.record(
                                row.getActorId(),
                                "AUDIT_EXPORT",
                                row.getId(),
                                "AUDIT_EXPORT_COMPLETE",
                                "SUCCESS",
                                null,
                                null,
                                Map.of(
                                        "name",
                                        "操作日志导出",
                                        "rowCount",
                                        Integer.toString(completed),
                                        "fileBytes",
                                        row.getFileBytes().toString()));
                    });
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            fail(job, "WORKER_STOPPED");
        } catch (Exception ex) {
            LoggerFactory.getLogger(getClass())
                    .warn(
                            "Audit export failed traceId={} exportId={} errorType={}",
                            MDC.get("traceId"),
                            job.getId(),
                            ex.getClass().getSimpleName());
            fail(job, ex instanceof ExportFailure f ? f.reason : "EXPORT_IO_ERROR");
        }
        return true;
    }

    void expireFiles() {
        for (var row :
                jobs.selectList(
                        new LambdaQueryWrapper<AuditExportEntity>()
                                .eq(AuditExportEntity::getStorageKey, storage.key())
                                .eq(AuditExportEntity::getFileRemoved, false)
                                .and(
                                        w ->
                                                w.le(AuditExportEntity::getExpiresAt, now())
                                                        .or()
                                                        .in(
                                                                AuditExportEntity::getState,
                                                                "FAILED",
                                                                "CANCELLED"))
                                .last("LIMIT 20"))) {
            if ("RUNNING".equals(row.getState())
                    && row.getLeaseUntil() != null
                    && row.getLeaseUntil().isAfter(now())) continue;
            try {
                storage.remove(row.getId());
            } catch (IOException ex) {
                continue;
            }
            jobs.update(
                    null,
                    new LambdaUpdateWrapper<AuditExportEntity>()
                            .eq(AuditExportEntity::getId, row.getId())
                            .eq(AuditExportEntity::getState, row.getState())
                            .set(
                                    AuditExportEntity::getState,
                                    row.getExpiresAt().isAfter(now()) ? row.getState() : "EXPIRED")
                            .set(AuditExportEntity::getFileRemoved, true));
        }
    }

    private boolean heartbeat(long id, int count) {
        return jobs.update(
                        null,
                        new LambdaUpdateWrapper<AuditExportEntity>()
                                .eq(AuditExportEntity::getId, id)
                                .eq(AuditExportEntity::getState, "RUNNING")
                                .eq(AuditExportEntity::getWorkerId, worker)
                                .gt(AuditExportEntity::getLeaseUntil, now())
                                .set(AuditExportEntity::getLeaseUntil, now().plusMinutes(2))
                                .set(AuditExportEntity::getRowCount, count))
                == 1;
    }

    private void fail(AuditExportEntity job, String reason) {
        jobs.update(
                null,
                new LambdaUpdateWrapper<AuditExportEntity>()
                        .eq(AuditExportEntity::getId, job.getId())
                        .eq(AuditExportEntity::getState, "RUNNING")
                        .eq(AuditExportEntity::getWorkerId, worker)
                        .set(AuditExportEntity::getState, "FAILED")
                        .set(AuditExportEntity::getReasonCode, reason)
                        .set(AuditExportEntity::getFinishedAt, now())
                        .set(AuditExportEntity::getLeaseUntil, null));
        try {
            storage.remove(job.getId());
            jobs.update(
                    null,
                    new LambdaUpdateWrapper<AuditExportEntity>()
                            .eq(AuditExportEntity::getId, job.getId())
                            .set(AuditExportEntity::getFileRemoved, true));
        } catch (IOException ignored) {
        }
    }

    private boolean running(AuditExportEntity row) {
        return row != null
                && "RUNNING".equals(row.getState())
                && worker.equals(row.getWorkerId())
                && row.getLeaseUntil() != null
                && row.getLeaseUntil().isAfter(now());
    }

    private LocalDateTime now() {
        return PlatformTime.now(clock).truncatedTo(ChronoUnit.MICROS);
    }

    private static class ExportFailure extends RuntimeException {
        final String reason;

        ExportFailure(String reason) {
            super(reason);
            this.reason = reason;
        }
    }
}
