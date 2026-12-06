package com.streamfusion.platform.nodes;

import java.time.LocalDateTime;
import java.util.Map;

public record NodeRecord(
        String nodeId,
        String name,
        String protocol,
        String host,
        Integer port,
        String version,
        boolean tokenConfigured,
        String tokenHint,
        LocalDateTime tokenUpdatedAt,
        LocalDateTime lastProbeAt,
        Boolean lastProbeOk,
        String lastProbeMessage,
        Integer maxTasks,
        String schedulable,
        boolean allowCredentialedStream,
        String remark,
        String reportedName,
        String instanceId,
        String connectionState,
        LocalDateTime lastHeartbeatAt,
        Map<String, String> scenarios,
        NodeCapability capability,
        LocalDateTime reportedAt,
        boolean capabilityStale,
        String reportStatus,
        int acceptedAssignments,
        AssignmentCounts assignmentCounts) {

    public record AssignmentCounts(
            int pendingSync, int accepted, int running, int revoking, int failed) {
        public int totalAssigned() {
            return pendingSync + accepted + running;
        }
    }
}
