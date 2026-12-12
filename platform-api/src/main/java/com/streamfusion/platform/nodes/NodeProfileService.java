package com.streamfusion.platform.nodes;

import com.streamfusion.platform.algorithm.task.mapper.TaskAssignmentMapper;
import com.streamfusion.platform.audit.pojo.dto.AuditContextDto;
import com.streamfusion.platform.audit.service.AuditService;
import com.streamfusion.platform.common.exception.BusinessException;
import com.streamfusion.platform.common.exception.ErrorCode;
import com.streamfusion.platform.common.util.PlatformTime;
import com.streamfusion.platform.system.access.service.AccessWriteLock;
import com.streamfusion.platform.system.auth.security.ModuleAuthorizationService;
import com.streamfusion.platform.system.auth.service.CurrentUserService;
import java.time.Clock;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import lombok.RequiredArgsConstructor;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

@Service
@RequiredArgsConstructor
public class NodeProfileService {
    private final JdbcTemplate db;
    private final NodeRegistry registry;
    private final TaskAssignmentMapper assignments;
    private final AlgorithmNodeTokenStore tokenStore;
    private final NodeHealthProbe healthProbe;
    private final AccessWriteLock writeLock;
    private final CurrentUserService current;
    private final ModuleAuthorizationService authorization;
    private final AuditService audit;
    private final Clock clock;
    private final TransactionTemplate transactions;
    private final ApplicationEventPublisher events;

    private record ExistingProfile(
            String protocol,
            String host,
            int port,
            String schedulable,
            boolean allowCredentialedStream) {}

    private long actor() {
        writeLock.acquire();
        long id = current.requireNormal().getId();
        authorization.recheckCurrentRequest(id);
        return id;
    }

    @Transactional
    public NodeProvisionVo create(NodeProfileInput input, AuditContextDto context) {
        long actor = actor();
        if (input.version() != null) throw BusinessException.error(ErrorCode.CONFLICT);
        var token = tokenStore.generate();
        var now = PlatformTime.nowMicros(clock);
        String name = input.name().strip();
        String remark = normalizeRemark(input.remark());
        String schedulable = input.schedulable() == null ? "ACTIVE" : input.schedulable();
        boolean allowCredentialed =
                input.allowCredentialedStream() == null || input.allowCredentialedStream();
        try {
            db.update(
                    """
                    INSERT INTO algo_node_profile(
                        node_id, display_name, management_protocol, management_host, management_port,
                        access_token_hash, access_token_hint, token_updated_at, max_tasks,
                        schedulable, allow_credentialed_stream, remark, version,
                        created_at, updated_at
                    ) VALUES(?,?,?,?,?,?,?,?,?,?,?,?,1,?,?)
                    """,
                    input.nodeId(),
                    name,
                    input.protocol(),
                    input.host(),
                    input.port(),
                    token.tokenHash(),
                    token.tokenHint(),
                    now,
                    input.maxTasks(),
                    schedulable,
                    allowCredentialed,
                    remark,
                    now,
                    now);
        } catch (DuplicateKeyException e) {
            throw BusinessException.error(ErrorCode.CONFLICT);
        }
        var createChanges = new LinkedHashMap<String, Object>();
        createChanges.put("code", input.nodeId());
        createChanges.put("name", name);
        createChanges.put("schedulable", schedulable);
        createChanges.put("allowCredentialedStream", Boolean.toString(allowCredentialed));
        if (input.maxTasks() != null) {
            createChanges.put("maxTasks", Integer.toString(input.maxTasks()));
        }
        audit.record(actor, "ALGO_NODE", null, "CREATE", "SUCCESS", null, context, createChanges);
        return new NodeProvisionVo(registry.get(input.nodeId()), token.rawToken());
    }

    @Transactional
    public NodeRecord update(String id, NodeProfileInput input, AuditContextDto context) {
        long actor = actor();
        if (!id.equals(input.nodeId())) throw BusinessException.error(ErrorCode.VALIDATION_ERROR);
        if (input.version() == null) throw BusinessException.error(ErrorCode.PRECONDITION_REQUIRED);
        var existing =
                db.query(
                        "SELECT management_protocol, management_host, management_port, schedulable, allow_credentialed_stream FROM algo_node_profile WHERE node_id=?",
                        (rs, i) ->
                                new ExistingProfile(
                                        rs.getString("management_protocol"),
                                        rs.getString("management_host"),
                                        rs.getInt("management_port"),
                                        rs.getString("schedulable"),
                                        rs.getBoolean("allow_credentialed_stream")),
                        id);
        if (existing.isEmpty()) throw BusinessException.error(ErrorCode.NOT_FOUND);
        var prev = existing.getFirst();
        boolean addressChanged =
                !Objects.equals(prev.protocol(), input.protocol())
                        || !Objects.equals(prev.host(), input.host())
                        || prev.port() != input.port();
        var now = PlatformTime.nowMicros(clock);
        String name = input.name().strip();
        String remark = normalizeRemark(input.remark());
        String schedulable =
                input.schedulable() != null
                        ? input.schedulable()
                        : (prev.schedulable() != null ? prev.schedulable() : "ACTIVE");
        boolean allowCredentialed =
                input.allowCredentialedStream() != null
                        ? input.allowCredentialedStream()
                        : prev.allowCredentialedStream();
        int updated =
                addressChanged
                        ? db.update(
                                """
                                UPDATE algo_node_profile
                                SET display_name=?, management_protocol=?, management_host=?, management_port=?,
                                    max_tasks=?, schedulable=?, allow_credentialed_stream=?,
                                    remark=?, last_probe_at=NULL, last_probe_ok=NULL, last_probe_message=NULL,
                                    updated_at=?, version=version+1
                                WHERE node_id=? AND version=?
                                """,
                                name,
                                input.protocol(),
                                input.host(),
                                input.port(),
                                input.maxTasks(),
                                schedulable,
                                allowCredentialed,
                                remark,
                                now,
                                id,
                                Long.parseLong(input.version()))
                        : db.update(
                                """
                                UPDATE algo_node_profile
                                SET display_name=?, management_protocol=?, management_host=?, management_port=?,
                                    max_tasks=?, schedulable=?, allow_credentialed_stream=?,
                                    remark=?, updated_at=?, version=version+1
                                WHERE node_id=? AND version=?
                                """,
                                name,
                                input.protocol(),
                                input.host(),
                                input.port(),
                                input.maxTasks(),
                                schedulable,
                                allowCredentialed,
                                remark,
                                now,
                                id,
                                Long.parseLong(input.version()));
        if (updated != 1) throw BusinessException.error(ErrorCode.VERSION_CONFLICT);
        var updateChanges = new LinkedHashMap<String, Object>();
        updateChanges.put("code", id);
        updateChanges.put("name", name);
        updateChanges.put("schedulable", schedulable);
        updateChanges.put("allowCredentialedStream", Boolean.toString(allowCredentialed));
        updateChanges.put(
                "maxTasks", input.maxTasks() == null ? "AUTO" : Integer.toString(input.maxTasks()));
        audit.record(actor, "ALGO_NODE", null, "UPDATE", "SUCCESS", null, context, updateChanges);
        return registry.get(id);
    }

    @Transactional
    public NodeProvisionVo rotateToken(String id, AuditContextDto context) {
        long actor = actor();
        var token = tokenStore.generate();
        var now = PlatformTime.nowMicros(clock);
        int updated =
                db.update(
                        """
                        UPDATE algo_node_profile
                        SET access_token_hash=?, access_token_hint=?, token_updated_at=?,
                            updated_at=?, version=version+1
                        WHERE node_id=?
                        """,
                        token.tokenHash(),
                        token.tokenHint(),
                        now,
                        now,
                        id);
        if (updated != 1) throw BusinessException.error(ErrorCode.NOT_FOUND);
        audit.record(
                actor,
                "ALGO_NODE",
                null,
                "ROTATE_TOKEN",
                "SUCCESS",
                null,
                context,
                Map.of("code", id));
        return new NodeProvisionVo(registry.get(id), token.rawToken());
    }

    public NodeProbeResponseVo probe(String id, AuditContextDto context) {
        var rows =
                db.queryForList(
                        "SELECT management_protocol, management_host, management_port FROM algo_node_profile WHERE node_id=?",
                        id);
        if (rows.isEmpty()) throw BusinessException.error(ErrorCode.NOT_FOUND);
        var row = rows.getFirst();
        String protocol = String.valueOf(row.get("management_protocol"));
        String host = String.valueOf(row.get("management_host"));
        int port = ((Number) row.get("management_port")).intValue();
        NodeProbeResult result = healthProbe.probe(protocol, host, port);
        transactions.executeWithoutResult(
                status -> {
                    long actor = actor();
                    int updated =
                            db.update(
                                    """
                                    UPDATE algo_node_profile
                                    SET last_probe_at=?, last_probe_ok=?, last_probe_message=?, updated_at=?
                                    WHERE node_id=?
                                    """,
                                    result.probedAt(),
                                    result.reachable(),
                                    truncate(result.message(), 255),
                                    result.probedAt(),
                                    id);
                    if (updated != 1) throw BusinessException.error(ErrorCode.NOT_FOUND);
                    audit.record(
                            actor,
                            "ALGO_NODE",
                            null,
                            "PROBE",
                            result.reachable() ? "SUCCESS" : "FAILURE",
                            null,
                            context,
                            Map.of(
                                    "code",
                                    id,
                                    "afterState",
                                    result.reachable() ? "REACHABLE" : "UNREACHABLE"));
                });
        return new NodeProbeResponseVo(registry.get(id), result);
    }

    public NodeProbeResult probeAddress(NodeProbeInput input) {
        return healthProbe.probe(input.protocol(), input.host(), input.port());
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public void delete(String id, AuditContextDto context) {
        long actor = actor();
        // Serialize the last eligibility check with dispatch and instance replacement.
        db.queryForList(
                "SELECT node_id FROM algo_node WHERE node_id=? FOR UPDATE", String.class, id);
        if (assignments.blockingAssignments(id, PlatformTime.nowMicros(clock)) > 0) {
            throw BusinessException.error(ErrorCode.CONFLICT);
        }
        int capabilities = db.update("DELETE FROM algo_node_capability WHERE node_id=?", id);
        int runtimeNodes = db.update("DELETE FROM algo_node WHERE node_id=?", id);
        int profiles = db.update("DELETE FROM algo_node_profile WHERE node_id=?", id);
        if (capabilities == 0 && runtimeNodes == 0 && profiles == 0) {
            throw BusinessException.error(ErrorCode.NOT_FOUND);
        }
        events.publishEvent(new NodeDeletedEvent(id));
        audit.record(
                actor, "ALGO_NODE", null, "DELETE", "SUCCESS", null, context, Map.of("code", id));
    }

    private static String normalizeRemark(String remark) {
        if (remark == null) return null;
        String stripped = remark.strip();
        return stripped.isEmpty() ? null : stripped;
    }

    private static String truncate(String text, int max) {
        if (text == null || text.length() <= max) return text;
        return text.substring(0, max);
    }
}
