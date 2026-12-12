package com.streamfusion.platform.algorithm.task.mapper;

import java.time.LocalDateTime;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

@Mapper
public interface VideoReceiptMapper {
    record Origin(
            String sourceNodeId,
            String runId,
            String bindingId,
            String scenarioCode,
            String resultKind,
            LocalDateTime observedAt,
            LocalDateTime acceptedAt,
            LocalDateTime startedAt,
            LocalDateTime leaseUntil,
            LocalDateTime stoppedAt,
            LocalDateTime videoRevokedAt,
            String specText,
            String specSha256,
            Long storageInstanceId,
            String bucket,
            String videoJson) {}

    @Select(
            """
            SELECT e.source_node_id,e.run_id,e.binding_id,e.scenario_code,e.result_kind,e.observed_at,
                   a.accepted_at,a.started_at,a.lease_until,a.stopped_at,a.video_revoked_at,a.spec_text,a.spec_sha256,
                   e.storage_instance_id,e.bucket,e.video_json
            FROM algo_task_result e
            JOIN algo_task_assignment a ON a.id=e.assignment_id AND a.task_version=e.task_version
                 AND a.task_id=e.task_id AND a.epoch=e.assignment_epoch AND a.node_id=e.source_node_id
                 AND a.instance_id=e.source_instance_id AND a.run_id=e.run_id
            JOIN algo_task_version v ON v.task_id=e.task_id AND v.task_version=e.task_version
                 AND v.camera_id=e.camera_id
            WHERE e.event_id=#{id} AND e.last_revision IS NOT NULL
            """)
    Origin origin(String id);

    // Object verification is outside the database transaction. Recheck mutable authority here.
    @Update(
            """
            UPDATE algo_task_result SET video_json=#{receipt}
             WHERE event_id=#{id} AND video_json IS NULL AND source_node_id=#{node}
               AND EXISTS (SELECT 1 FROM algo_node n WHERE n.node_id=#{node} AND n.instance_id=#{instance})
               AND EXISTS (SELECT 1 FROM algo_task_assignment a
                  WHERE a.id=algo_task_result.assignment_id AND a.task_version=algo_task_result.task_version
                    AND a.run_id=algo_task_result.run_id AND a.spec_sha256=#{specSha256} AND a.lease_until >= #{end}
                    AND a.lease_until > algo_task_result.observed_at
                    AND (a.video_revoked_at IS NULL OR (a.video_revoked_at >= #{end} AND a.video_revoked_at > algo_task_result.observed_at))
                    AND (a.stopped_at IS NULL OR (a.stopped_at >= #{end} AND a.stopped_at > algo_task_result.observed_at)))
               AND (storage_instance_id IS NULL OR
                    (storage_instance_id=#{storageId} AND bucket=#{bucket}) OR #{storageId} IS NULL)
            """)
    int attach(
            String id,
            String node,
            String instance,
            String specSha256,
            LocalDateTime end,
            Long storageId,
            String bucket,
            String receipt);
}
