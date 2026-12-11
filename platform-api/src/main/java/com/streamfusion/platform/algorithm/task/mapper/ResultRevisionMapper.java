package com.streamfusion.platform.algorithm.task.mapper;

import com.streamfusion.platform.algorithm.task.pojo.dto.ResultBatch.Annotation;
import com.streamfusion.platform.algorithm.task.pojo.dto.ResultBatch.Open;
import java.time.LocalDateTime;
import org.apache.ibatis.annotations.*;

@Mapper
public interface ResultRevisionMapper {
    record Origin(
            long assignmentId,
            long taskId,
            long epoch,
            String nodeId,
            String instanceId,
            String nodeNameSnapshot,
            String runId,
            long cameraId,
            String state,
            LocalDateTime startedAt) {}

    @Select(
            """
        SELECT a.id AS assignment_id,a.task_id,a.epoch,a.node_id,a.instance_id,a.node_name_snapshot,a.run_id,
               v.camera_id,a.state,a.started_at FROM algo_task_assignment a
        JOIN algo_task_version v ON v.task_id=a.task_id AND v.task_version=a.task_version
        WHERE a.id=#{assignmentId} AND a.task_version=#{version} AND a.node_id=#{node}
        """)
    Origin origin(long assignmentId, long version, String node);

    @Select("SELECT COUNT(*) FROM algo_node WHERE node_id=#{node} AND instance_id=#{instance}")
    int registered(String node, String instance);

    record Current(
            String sourceNodeId,
            Integer lastRevision,
            String annotatedState,
            String evidenceRef,
            Long storageInstanceId,
            String bucket,
            String objectKey) {}

    @Select(
            """
        SELECT source_node_id,last_revision,annotated_state,evidence_ref,storage_instance_id,bucket,object_key
        FROM algo_task_result WHERE event_id=#{id} FOR UPDATE
        """)
    Current lock(String id);

    @Select(
            """
        SELECT source_node_id,last_revision,annotated_state,evidence_ref,storage_instance_id,bucket,object_key
        FROM algo_task_result WHERE event_id=#{id} AND source_node_id=#{node} AND evidence_ref=#{image}
          AND last_revision=#{previous} AND annotated_state=#{state}
        """)
    Current pendingImage(String id, String node, String image, int previous, String state);

    record Receipt(String payloadSha256, LocalDateTime acceptedAt) {}

    @Select(
            "SELECT payload_sha256,accepted_at FROM algo_task_result_receipt WHERE event_id=#{id} AND revision=#{revision}")
    Receipt receipt(String id, int revision);

    @Insert(
            """
        INSERT INTO algo_task_result_receipt(event_id,revision,operation,payload_sha256,accepted_at)
        VALUES(#{id},#{revision},#{op},#{hash},#{at})
        """)
    void append(String id, int revision, String op, String hash, LocalDateTime at);

    @Update(
            """
        UPDATE algo_task_result SET last_revision=1,annotated_state=#{state},reason_code=#{e.reasonCode},
          time_source=#{e.timeSource},subject_key=#{e.subjectKey},confidence=#{e.confidence},model_code=#{e.modelCode},
          model_sha256=#{e.modelSha256},source_width=#{e.sourceWidth},source_height=#{e.sourceHeight},
          total_box_count=#{e.totalBoxCount},boxes_json=#{boxes},storage_instance_id=#{instance},
          result_kind=COALESCE(#{e.resultKind}, 'ALARM'),output_json=#{output},
          bucket=#{bucket},object_key=#{objectKey} WHERE event_id=#{id} AND last_revision IS NULL
        """)
    int enrich(
            String id,
            Open e,
            String state,
            String boxes,
            String output,
            Long instance,
            String bucket,
            String objectKey);

    @Update(
            """
        UPDATE algo_task_result SET last_revision=#{revision},annotated_state=#{image.state},image_error_code=#{image.errorCode},
              image_size_bytes=#{image.sizeBytes},image_sha256=#{image.sha256},storage_instance_id=#{instance},
              bucket=#{bucket},object_key=#{objectKey}
        WHERE event_id=#{id} AND last_revision=#{revision}-1 AND annotated_state=#{previousState}
        """)
    int finish(
            String id,
            int revision,
            String previousState,
            Annotation image,
            Long instance,
            String bucket,
            String objectKey);
}
