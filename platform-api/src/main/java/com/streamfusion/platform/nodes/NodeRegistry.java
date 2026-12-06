package com.streamfusion.platform.nodes;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.streamfusion.platform.algorithm.task.config.AlgorithmNodeProperties;
import com.streamfusion.platform.common.exception.BusinessException;
import com.streamfusion.platform.common.exception.ErrorCode;
import com.streamfusion.platform.common.pojo.vo.PageResultVo;
import com.streamfusion.platform.common.util.PlatformTime;
import com.streamfusion.platform.common.util.SqlPatterns;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Clock;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
public class NodeRegistry {
    private final JdbcTemplate db;
    private final ObjectMapper json;
    private final Clock clock;
    private final AlgorithmNodeProperties settings;

    private static final String IDS =
            "(SELECT node_id FROM algo_node_profile UNION SELECT node_id FROM algo_node) ids";
    private static final String FROM_TABLES =
            """
        FROM %s
        LEFT JOIN algo_node_profile p ON p.node_id=ids.node_id
        LEFT JOIN algo_node n ON n.node_id=ids.node_id
        LEFT JOIN algo_node_capability c ON c.node_id=n.node_id AND c.instance_id=n.instance_id
        """
                    .formatted(IDS);
    private static final String SELECT_COLUMNS =
            """
        SELECT ids.node_id, p.display_name, p.management_protocol, p.management_host,
               p.management_port, p.version, (p.access_token_hash IS NOT NULL) AS has_profile_token,
               p.access_token_hint, p.token_updated_at, p.last_probe_at, p.last_probe_ok,
               p.last_probe_message, p.max_tasks, p.schedulable, p.allow_credentialed_stream,
               p.remark, n.name, n.instance_id, n.last_heartbeat_at,
               n.scenario_codes, c.report_json, c.received_at, c.last_attempt_ok,
               (SELECT COUNT(*) FROM algo_task_assignment a
                JOIN algo_task t ON t.active_assignment_id=a.id AND t.published_version=a.task_version
                WHERE a.node_id=n.node_id AND a.instance_id=n.instance_id
                  AND a.state='PENDING_SYNC' AND t.desired_state='RUNNING') AS pending_sync_count,
               (SELECT COUNT(*) FROM algo_task_assignment a
                JOIN algo_task t ON t.active_assignment_id=a.id AND t.published_version=a.task_version
                WHERE a.node_id=n.node_id AND a.instance_id=n.instance_id
                  AND a.state='ACCEPTED' AND t.desired_state='RUNNING') AS accepted_only_count,
               (SELECT COUNT(*) FROM algo_task_assignment a
                JOIN algo_task t ON t.active_assignment_id=a.id AND t.published_version=a.task_version
                WHERE a.node_id=n.node_id AND a.instance_id=n.instance_id
                  AND a.state='RUNNING' AND t.desired_state='RUNNING') AS running_count,
               (SELECT COUNT(*) FROM algo_task_assignment a
                WHERE a.node_id=n.node_id AND a.instance_id=n.instance_id
                  AND a.state='REVOKING') AS revoking_count,
               (SELECT COUNT(*) FROM algo_task_assignment a
                JOIN algo_task t ON t.active_assignment_id=a.id AND t.published_version=a.task_version
                WHERE a.node_id=n.node_id AND a.instance_id=n.instance_id
                  AND a.state IN ('REJECTED', 'FAILED') AND t.desired_state='RUNNING') AS failed_count
        """
                    + FROM_TABLES;

    @Transactional(readOnly = true)
    public PageResultVo<NodeRecord> list(int page, int size, String keyword, String state) {
        var clauses = new ArrayList<String>();
        var params = new ArrayList<Object>();
        if (keyword != null && !keyword.isBlank()) {
            String pattern = SqlPatterns.containsPattern(keyword.trim().toLowerCase(Locale.ROOT));
            clauses.add(
                    "(LOWER(ids.node_id) LIKE ? ESCAPE '!'"
                            + " OR LOWER(COALESCE(p.display_name,'')) LIKE ? ESCAPE '!'"
                            + " OR LOWER(COALESCE(n.name,'')) LIKE ? ESCAPE '!'"
                            + " OR LOWER(COALESCE(p.management_host,'')) LIKE ? ESCAPE '!')");
            params.add(pattern);
            params.add(pattern);
            params.add(pattern);
            params.add(pattern);
        }
        if (state != null && !state.isBlank()) {
            var since = PlatformTime.nowMicros(clock).minusSeconds(45);
            switch (state) {
                case "ONLINE" -> {
                    clauses.add("n.last_heartbeat_at IS NOT NULL AND n.last_heartbeat_at > ?");
                    params.add(since);
                }
                case "OFFLINE" -> {
                    clauses.add("n.last_heartbeat_at IS NOT NULL AND n.last_heartbeat_at <= ?");
                    params.add(since);
                }
                case "PENDING" -> clauses.add("n.last_heartbeat_at IS NULL");
                default -> {}
            }
        }
        String where = clauses.isEmpty() ? "" : " WHERE " + String.join(" AND ", clauses);
        Long totalValue =
                db.queryForObject(
                        "SELECT COUNT(*) " + FROM_TABLES + where, Long.class, params.toArray());
        long total = totalValue == null ? 0L : totalValue;
        List<Object> pageParams = new ArrayList<>(params);
        pageParams.add(size);
        pageParams.add((long) (page - 1) * size);
        var rows =
                db.query(
                        SELECT_COLUMNS + where + " ORDER BY ids.node_id LIMIT ? OFFSET ?",
                        this::read,
                        pageParams.toArray());
        return new PageResultVo<>(rows, page, size, total);
    }

    @Transactional(readOnly = true)
    public NodeRecord get(String id) {
        return db.query(SELECT_COLUMNS + " WHERE ids.node_id=?", this::read, id).stream()
                .findFirst()
                .orElseThrow(() -> BusinessException.error(ErrorCode.NOT_FOUND));
    }

    private static String reportStatus(
            Boolean lastAttemptOk, LocalDateTime reported, LocalDateTime since) {
        if (Boolean.FALSE.equals(lastAttemptOk)) return "REJECTED";
        if (reported == null) return "PENDING";
        return reported.isAfter(since) ? "CURRENT" : "STALE";
    }

    private NodeRecord read(ResultSet r, int index) throws SQLException {
        String nodeId = r.getString("node_id");
        var heartbeat = r.getObject("last_heartbeat_at", LocalDateTime.class);
        var reported = r.getObject("received_at", LocalDateTime.class);
        var since = PlatformTime.nowMicros(clock).minusSeconds(45);
        String state =
                heartbeat == null ? "PENDING" : heartbeat.isAfter(since) ? "ONLINE" : "OFFLINE";
        String declared = r.getString("scenario_codes"), report = r.getString("report_json");
        boolean tokenConfigured =
                r.getBoolean("has_profile_token") || settings.getNodeTokens().containsKey(nodeId);
        try {
            Map<String, String> scenarios =
                    declared == null
                            ? Map.of()
                            : json.readValue(declared, new TypeReference<>() {});
            String schedulable = r.getString("schedulable");
            Boolean allowCred = r.getObject("allow_credentialed_stream", Boolean.class);
            boolean allowCredentialed =
                    allowCred != null
                            ? allowCred
                            : settings.getCredentialedStreamNodes().contains(nodeId);
            int pendingSync = r.getInt("pending_sync_count");
            int acceptedOnly = r.getInt("accepted_only_count");
            int runningCount = r.getInt("running_count");
            int revokingCount = r.getInt("revoking_count");
            int failedCount = r.getInt("failed_count");
            var counts =
                    new NodeRecord.AssignmentCounts(
                            pendingSync, acceptedOnly, runningCount, revokingCount, failedCount);
            return new NodeRecord(
                    nodeId,
                    r.getString("display_name") != null
                            ? r.getString("display_name")
                            : r.getString("name"),
                    r.getString("management_protocol"),
                    r.getString("management_host"),
                    r.getObject("management_port", Integer.class),
                    r.getString("version"),
                    tokenConfigured,
                    r.getString("access_token_hint"),
                    r.getObject("token_updated_at", LocalDateTime.class),
                    r.getObject("last_probe_at", LocalDateTime.class),
                    r.getObject("last_probe_ok", Boolean.class),
                    r.getString("last_probe_message"),
                    r.getObject("max_tasks", Integer.class),
                    schedulable != null ? schedulable : "ACTIVE",
                    allowCredentialed,
                    r.getString("remark"),
                    r.getString("name"),
                    r.getString("instance_id"),
                    state,
                    heartbeat,
                    scenarios,
                    report == null ? null : json.readValue(report, NodeCapability.class),
                    reported,
                    reported != null && !reported.isAfter(since),
                    reportStatus(r.getObject("last_attempt_ok", Boolean.class), reported, since),
                    acceptedOnly + runningCount,
                    counts);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("Invalid stored node report", e);
        }
    }
}
