package com.streamfusion.platform.media.preview.node.repository;

import com.streamfusion.platform.media.preview.PreviewFailure;
import com.streamfusion.platform.media.preview.control.PreviewControl.Command;
import com.streamfusion.platform.media.preview.control.PreviewControl.Receipt;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;

/** Persistence journal for bounded remote node command operations and receipts. */
final class PreviewOperationDao {
    private final JdbcTemplate sql;

    PreviewOperationDao(JdbcTemplate sql) {
        this.sql = sql;
    }

    void operation(Command command, String digest) {
        recordPending(
                command.operationId(),
                command.nodeId(),
                command.resourceId(),
                command.action().name(),
                digest,
                command.deadline());
    }

    String beginDirectOpen(String nodeId, String viewerId, String streamDigest, long cleanupAfter) {
        String operationId = UUID.randomUUID().toString();
        recordPending(operationId, nodeId, viewerId, "CREATE", streamDigest, cleanupAfter);
        return operationId;
    }

    private void recordPending(
            String operationId,
            String nodeId,
            String viewerId,
            String action,
            String digest,
            long deadline) {
        // Retain unresolved operations for recovery, including CREATEs for a shared source.
        sql.update(
                "DELETE FROM preview_operation WHERE deadline_at<? AND state IN ('SUCCEEDED','FAILED','CLOSED')",
                System.currentTimeMillis() - 120000);
        if (sql.queryForObject("SELECT COUNT(*) FROM preview_operation", Integer.class) >= 32768)
            throw new PreviewFailure("NODE_JOURNAL_FULL");
        sql.update(
                "INSERT INTO preview_operation(operation_id,node_id,viewer_id,action,command_digest,deadline_at,state) VALUES(?,?,?,?,?,?,'PENDING')",
                operationId,
                nodeId,
                viewerId,
                action,
                digest,
                deadline);
    }

    void directOpenSucceeded(String operationId) {
        sql.update(
                "UPDATE preview_operation SET state='SUCCEEDED' WHERE operation_id=? AND state IN ('PENDING','UNKNOWN')",
                operationId);
    }

    void confirmDirectClose(String nodeId, String streamDigest, long closeStartedAt) {
        // A timed-out CREATE can still reach ZLM. Only a close that started after its fence
        // can resolve that operation, even if the response to an earlier close arrived later.
        sql.update(
                "UPDATE preview_operation SET state='CLOSED',reason_code='RESOURCE_CLOSED' WHERE node_id=? AND command_digest=? AND action='CREATE' AND state IN ('PENDING','UNKNOWN') AND deadline_at<=?",
                nodeId,
                streamDigest,
                closeStartedAt);
        if (sql.queryForObject(
                        "SELECT COUNT(*) FROM preview_operation WHERE node_id=? AND command_digest=? AND action='CREATE' AND state IN ('PENDING','UNKNOWN')",
                        Integer.class,
                        nodeId,
                        streamDigest)
                > 0) throw new PreviewFailure("CLEANUP_PENDING");
    }

    void receipt(Receipt receipt) {
        sql.update(
                "UPDATE preview_operation SET state=?,reason_code=? WHERE operation_id=?",
                receipt.state(),
                receipt.reasonCode(),
                receipt.operationId());
    }

    void resolved(String id) {
        sql.update(
                "UPDATE preview_operation SET state='CLOSED',reason_code='RESOURCE_CLOSED' WHERE viewer_id=? AND state IN ('PENDING','UNKNOWN')",
                id);
    }
}
