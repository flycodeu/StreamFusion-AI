package com.streamfusion.platform.monitor.audit.maintenance.service;

import static com.streamfusion.platform.common.exception.BusinessException.error;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.incrementer.DefaultIdentifierGenerator;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.streamfusion.platform.audit.mapper.AuditReadMapper;
import com.streamfusion.platform.audit.pojo.dto.AuditContextDto;
import com.streamfusion.platform.audit.pojo.dto.AuditCriteria;
import com.streamfusion.platform.audit.pojo.dto.AuditQueryDto;
import com.streamfusion.platform.audit.service.AuditChanges;
import com.streamfusion.platform.audit.service.AuditQueryService;
import com.streamfusion.platform.audit.service.AuditService;
import com.streamfusion.platform.common.exception.ErrorCode;
import com.streamfusion.platform.common.util.PlatformTime;
import com.streamfusion.platform.common.validation.DecimalInput;
import com.streamfusion.platform.monitor.audit.maintenance.entity.AuditExportEntity;
import com.streamfusion.platform.monitor.audit.mapper.AuditExportMapper;
import com.streamfusion.platform.monitor.audit.mapper.AuditRetentionMapper;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

/** Manages audit export job lifecycle; delegates serialization and worker leases to helpers. */
@Service
@RequiredArgsConstructor
public class AuditExportService {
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
    private final String worker = UUID.randomUUID().toString().replace("-", "");

    @Schema(name = "AuditExportCommand")
    public record Command(String clientRequestId, String format, AuditQueryDto filter) {}

    @Schema(name = "AuditExportView")
    public record View(
            String id,
            String actorId,
            String state,
            String format,
            int rowCount,
            long fileBytes,
            String reasonCode,
            Instant createdAt,
            Instant finishedAt,
            Instant expiresAt,
            boolean downloadable,
            AuditCriteria filter) {}

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public View create(Command command, AuditContextDto context) {
        long actor = access.lockActor();
        if (command == null
                || command.clientRequestId() == null
                || !command.clientRequestId().matches("[a-f0-9-]{36}")
                || !Set.of("CSV", "JSONL")
                        .contains(command.format() == null ? "" : command.format()))
            throw error(ErrorCode.VALIDATION_ERROR);
        var criteria = query.criteria(command.filter());
        String filter = encode(criteria);
        policies.lock();
        var prior =
                jobs.selectOne(
                        new LambdaQueryWrapper<AuditExportEntity>()
                                .eq(AuditExportEntity::getActorId, actor)
                                .eq(
                                        AuditExportEntity::getClientRequestId,
                                        command.clientRequestId()));
        if (prior != null) {
            if (!prior.getFilterJson().equals(filter)
                    || !prior.getFormat().equals(command.format())) throw error(ErrorCode.CONFLICT);
            return view(prior);
        }
        if (jobs.activeCount(now()) >= 4 || jobs.liveFiles() >= 5)
            throw error(ErrorCode.RATE_LIMITED).diagnosed("EXPORT_CAPACITY_REACHED");
        var first = rows.exportBatch(criteria, null, null, null, null);
        var row = new AuditExportEntity();
        row.setId(DefaultIdentifierGenerator.getInstance().nextId(row).longValue());
        row.setActorId(actor);
        row.setClientRequestId(command.clientRequestId());
        row.setFilterJson(filter);
        row.setFormat(command.format());
        row.setState("QUEUED");
        row.setStorageKey(storage.key());
        row.setCreatedAt(now());
        row.setExpiresAt(now().plusHours(24));
        row.setRowCount(0);
        row.setFileBytes(0L);
        row.setFileRemoved(false);
        if (!first.isEmpty()) {
            row.setUpperTime(first.getFirst().getCreatedAt());
            row.setUpperId(first.getFirst().getId());
        }
        jobs.insert(row);
        audit.record(
                actor,
                "AUDIT_EXPORT",
                row.getId(),
                "AUDIT_EXPORT_CREATE",
                "SUCCESS",
                null,
                context,
                Map.of("name", "操作日志导出", "format", row.getFormat()));
        return view(row);
    }

    public List<View> list() {
        long actor = access.actor();
        return jobs
                .selectList(
                        new LambdaQueryWrapper<AuditExportEntity>()
                                .eq(!access.superAdmin(actor), AuditExportEntity::getActorId, actor)
                                .orderByDesc(AuditExportEntity::getCreatedAt)
                                .orderByDesc(AuditExportEntity::getId)
                                .last("LIMIT 100"))
                .stream()
                .map(this::view)
                .toList();
    }

    public View detail(String id) {
        return view(owned(id));
    }

    @Transactional
    public View cancel(String id, AuditContextDto context) {
        policies.lock();
        var row = owned(id);
        if (Set.of("QUEUED", "RUNNING").contains(row.getState())) {
            row.setState("CANCELLED");
            row.setFinishedAt(now());
            jobs.updateById(row);
            audit.record(
                    access.actor(),
                    "AUDIT_EXPORT",
                    row.getId(),
                    "AUDIT_EXPORT_CANCEL",
                    "SUCCESS",
                    null,
                    context);
        }
        return view(row);
    }

    @Transactional
    public View remove(String id, AuditContextDto context) {
        policies.lock();
        var row = owned(id);
        if (!row.getStorageKey().equals(storage.key())
                || Set.of("QUEUED", "RUNNING").contains(row.getState()))
            throw error(ErrorCode.CONFLICT);
        try {
            storage.remove(row.getId());
        } catch (IOException ex) {
            throw error(ErrorCode.CONFLICT).diagnosed("EXPORT_FILE_BUSY");
        }
        row.setState("EXPIRED");
        row.setFileRemoved(true);
        jobs.updateById(row);
        audit.record(
                access.actor(),
                "AUDIT_EXPORT",
                row.getId(),
                "AUDIT_EXPORT_DELETE",
                "SUCCESS",
                null,
                context);
        return view(row);
    }

    public void download(String id, HttpServletResponse response, AuditContextDto context)
            throws IOException {
        var row = owned(id);
        if (!view(row).downloadable())
            throw error(ErrorCode.CONFLICT).diagnosed("EXPORT_NOT_AVAILABLE");
        AuditExportStorage.Download file;
        try {
            file = storage.open(row.getId());
        } catch (IOException ex) {
            throw error(ErrorCode.CONFLICT).diagnosed("EXPORT_NOT_AVAILABLE");
        }
        try (file) {
            AuditExportFormatter.applyDownloadHeaders(
                    response, row.getId(), row.getFormat(), row.getFileBytes());
            file.copyTo(response.getOutputStream());
        }
        audit.record(
                access.actor(),
                "AUDIT_EXPORT",
                row.getId(),
                "AUDIT_EXPORT_DOWNLOAD",
                "SUCCESS",
                null,
                context);
    }

    /** Called only by the maintenance worker. A persisted lease fences lost workers. */
    public boolean workOne() {
        return jobRunner().workOne();
    }

    public void expireFiles() {
        jobRunner().expireFiles();
    }

    private AuditExportJobRunner jobRunner() {
        return new AuditExportJobRunner(
                jobs, policies, rows, query, changes, access, audit, storage, json, manager, clock,
                worker);
    }

    private AuditExportEntity owned(String id) {
        long actor = access.actor();
        var row = jobs.selectById(DecimalInput.id(id, "exportId"));
        if (row == null || row.getActorId() != actor && !access.superAdmin(actor))
            throw error(ErrorCode.NOT_FOUND);
        return row;
    }

    private View view(AuditExportEntity r) {
        try {
            return new View(
                    r.getId().toString(),
                    r.getActorId().toString(),
                    r.getState(),
                    r.getFormat(),
                    r.getRowCount(),
                    r.getFileBytes(),
                    r.getReasonCode(),
                    instant(r.getCreatedAt()),
                    instant(r.getFinishedAt()),
                    instant(r.getExpiresAt()),
                    "COMPLETED".equals(r.getState())
                            && r.getExpiresAt().isAfter(now())
                            && storage.key().equals(r.getStorageKey())
                            && storage.available(r.getId()),
                    json.readValue(r.getFilterJson(), AuditCriteria.class));
        } catch (IOException ex) {
            throw error(ErrorCode.INTERNAL_ERROR);
        }
    }

    private String encode(Object value) {
        try {
            return json.writeValueAsString(value);
        } catch (IOException ex) {
            throw error(ErrorCode.VALIDATION_ERROR);
        }
    }

    private LocalDateTime now() {
        return PlatformTime.now(clock).truncatedTo(ChronoUnit.MICROS);
    }

    private static Instant instant(LocalDateTime time) {
        return PlatformTime.toInstant(time);
    }
}
