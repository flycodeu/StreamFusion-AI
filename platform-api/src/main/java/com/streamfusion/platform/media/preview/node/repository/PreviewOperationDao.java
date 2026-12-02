package com.streamfusion.platform.media.preview.node.repository;

import com.streamfusion.platform.media.preview.PreviewFailure;
import com.streamfusion.platform.media.preview.control.PreviewControl.Command;
import com.streamfusion.platform.media.preview.control.PreviewControl.Receipt;
import org.springframework.jdbc.core.JdbcTemplate;

/** Persistence journal for bounded remote node command operations and receipts. */
final class PreviewOperationDao {
    private final JdbcTemplate sql;

    PreviewOperationDao(JdbcTemplate sql) {
        this.sql = sql;
    }

    void operation(Command command, String digest) {
        // Terminal history is bounded in time and count; unresolved operations keep their viewer.
        sql.update(
                "DELETE FROM preview_operation WHERE deadline_at<? AND state IN ('SUCCEEDED','FAILED','CLOSED')",
                System.currentTimeMillis() - 120000);
        if (sql.queryForObject("SELECT COUNT(*) FROM preview_operation", Integer.class) >= 32768)
            throw new PreviewFailure("NODE_JOURNAL_FULL");
        sql.update(
                "INSERT INTO preview_operation(operation_id,node_id,viewer_id,action,command_digest,deadline_at,state) VALUES(?,?,?,?,?,?,'PENDING')",
                command.operationId(),
                command.nodeId(),
                command.resourceId(),
                command.action().name(),
                digest,
                command.deadline());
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
