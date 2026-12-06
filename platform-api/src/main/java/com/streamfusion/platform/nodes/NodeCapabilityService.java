package com.streamfusion.platform.nodes;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.streamfusion.platform.common.util.PlatformTime;
import java.time.Clock;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
public class NodeCapabilityService {
    private final JdbcTemplate db;
    private final ObjectMapper json;
    private final Clock clock;

    private record Attempt(String instance, long sequence, boolean accepted) {}

    /**
     * Serialize reports with registration. Null report records a rejection without replacing the
     * last good sample.
     */
    @Transactional
    public boolean record(String node, UUID instance, Long sequence, NodeCapability report) {
        String owner = instance.toString();
        var owners =
                db.queryForList(
                        "SELECT instance_id FROM algo_node WHERE node_id=? FOR UPDATE",
                        String.class,
                        node);
        if (!owners.equals(java.util.List.of(owner))) return false;

        var previous =
                db.query(
                        "SELECT instance_id,sample_sequence,last_attempt_ok FROM algo_node_capability WHERE node_id=?",
                        (r, i) -> new Attempt(r.getString(1), r.getLong(2), r.getBoolean(3)),
                        node);
        var old = previous.isEmpty() ? null : previous.getFirst();
        boolean same = old != null && old.instance().equals(owner);
        long seq = sequence != null && sequence > 0 ? sequence : (same ? old.sequence() : 0);
        if (same
                && (seq < old.sequence()
                        || (seq == old.sequence() && report != null && old.accepted())))
            return true;

        // A retried acknowledgement can clear a rejection but must not rewrite an accepted sample.
        if (same && report != null && seq == old.sequence() && alreadyStored(node, owner, seq)) {
            db.update("UPDATE algo_node_capability SET last_attempt_ok=TRUE WHERE node_id=?", node);
            return true;
        }

        boolean accepted = report != null;
        String content = accepted ? encode(report) : null;
        var received = accepted ? PlatformTime.nowMicros(clock) : null;
        if (old == null) {
            db.update(
                    "INSERT INTO algo_node_capability(node_id,instance_id,sample_sequence,last_attempt_ok,report_json,received_at) VALUES(?,?,?,?,?,?)",
                    node,
                    owner,
                    seq,
                    accepted,
                    content,
                    received);
        } else if (same && !accepted) {
            db.update(
                    "UPDATE algo_node_capability SET sample_sequence=?,last_attempt_ok=FALSE WHERE node_id=?",
                    seq,
                    node);
        } else {
            db.update(
                    "UPDATE algo_node_capability SET instance_id=?,sample_sequence=?,last_attempt_ok=?,report_json=?,received_at=? WHERE node_id=?",
                    owner,
                    seq,
                    accepted,
                    content,
                    received,
                    node);
        }
        return true;
    }

    private boolean alreadyStored(String node, String instance, long sequence) {
        String content =
                db.queryForObject(
                        "SELECT report_json FROM algo_node_capability WHERE node_id=? AND instance_id=?",
                        String.class,
                        node,
                        instance);
        try {
            return content != null && json.readTree(content).path("sequence").asLong() == sequence;
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("Invalid stored capability report", e);
        }
    }

    private String encode(NodeCapability report) {
        try {
            return json.writeValueAsString(report);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException(e);
        }
    }
}
