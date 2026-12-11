package com.streamfusion.platform.algorithm.task.service.impl;

import com.streamfusion.platform.algorithm.result.ResultObjectKeys;
import com.streamfusion.platform.algorithm.task.mapper.ResultRevisionMapper;
import com.streamfusion.platform.algorithm.task.pojo.dto.NodeDetectionDto;
import com.streamfusion.platform.algorithm.task.pojo.dto.ResultBatch.*;
import com.streamfusion.platform.common.exception.BusinessException;
import com.streamfusion.platform.common.exception.ErrorCode;
import com.streamfusion.platform.common.util.PlatformTime;
import com.streamfusion.platform.common.validation.DecimalInput;
import java.time.Clock;
import java.time.Duration;
import java.util.Objects;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
@EnableConfigurationProperties(ResultMediaLocations.class)
public class NodeResultRevisions {
    private final ResultRevisionMapper revisions;
    private final NodeTaskResults events;
    private final TaskLookupService tasks;
    private final TaskDocuments docs;
    private final ResultMediaLocations locations;
    private final Clock clock;

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public Ack accept(
            String node,
            UUID currentInstance,
            int index,
            Item item,
            ResultImageAvailability.Checked checked) {
        if (revisions.registered(node, currentInstance.toString()) != 1)
            throw BusinessException.error(ErrorCode.FORBIDDEN);
        String id = item.eventId().toString();
        String hash = TaskDocuments.digest(docs.encode(item));
        ResultRevisionMapper.Origin origin = null;
        if (item instanceof Open open) {
            origin =
                    revisions.origin(
                            DecimalInput.id(open.assignmentId(), "assignmentId"),
                            open.taskVersion(),
                            node);
            if (origin == null
                    || !open.taskId().equals(Long.toString(origin.taskId()))
                    || !open.cameraId().equals(Long.toString(origin.cameraId()))
                    || open.assignmentEpoch() != origin.epoch())
                throw BusinessException.error(ErrorCode.NOT_FOUND);
            tasks.task(origin.taskId(), true);
        }
        var existing = revisions.lock(id);
        if (existing != null) {
            if (!node.equals(existing.sourceNodeId()))
                throw BusinessException.error(ErrorCode.FORBIDDEN);
            var receipt = revisions.receipt(id, item.revision());
            if (receipt != null) {
                if (!hash.equals(receipt.payloadSha256()))
                    throw BusinessException.error(ErrorCode.CONFLICT);
                return new Ack(
                        index,
                        id,
                        item.revision(),
                        "DUPLICATE",
                        null,
                        PlatformTime.toInstant(receipt.acceptedAt()));
            }
        }

        var acceptedAt = PlatformTime.nowMicros(clock);
        if (item instanceof Open open) {
            if (existing != null) throw BusinessException.error(ErrorCode.CONFLICT);
            if (origin.startedAt() == null
                    && ("ACCEPTED".equals(origin.state()) || "PENDING_SYNC".equals(origin.state())))
                return retry(index, item, "RUN_RECEIPT_PENDING");
            if (!open.runId().equals(origin.runId())
                    || open.observedAt().isBefore(clock.instant().minus(Duration.ofHours(72))))
                throw TaskRules.invalid("runId");
            var annotated = open.evidence().annotated();
            // Reuse the v1 transaction's frozen schedule, binding and observed lease window checks.
            // The historical instance is taken from the original allocation after authenticating
            // today's node.
            events.storeObservation(
                    origin,
                    new NodeDetectionDto(
                            open.eventId(),
                            open.assignmentId(),
                            open.taskVersion(),
                            open.runId(),
                            open.bindingId(),
                            open.observedAt(),
                            annotated.evidenceId()),
                    open,
                    acceptedAt);
            var location = annotated.evidenceId() == null ? null : locations.nodes().get(node);
            String key =
                    location == null
                            ? null
                            : annotated.objectKey() != null
                                    ? annotated.objectKey()
                                    : ResultObjectKeys.legacyAnnotatedKey(annotated.evidenceId());
            if (revisions.enrich(
                            id,
                            open,
                            annotated.state(),
                            docs.encode(open.boxes()),
                            open.output() == null ? null : docs.encode(open.output()),
                            location == null ? null : location.instanceId(),
                            location == null ? null : location.bucket(),
                            key)
                    != 1) throw BusinessException.error(ErrorCode.CONFLICT);
        } else {
            if (existing == null) return retry(index, item, "PREVIOUS_REVISION_MISSING");
            var image = item.evidence().annotated();
            String previousState = item.revision() == 3 ? "MISSING" : "PENDING";
            if (!Objects.equals(existing.lastRevision(), item.revision() - 1)
                    || !previousState.equals(existing.annotatedState())
                    || !image.evidenceId().toString().equals(existing.evidenceRef()))
                throw BusinessException.error(ErrorCode.CONFLICT);
            Long instance = existing.storageInstanceId();
            String bucket = existing.bucket();
            String key = existing.objectKey();
            if ("READY".equals(image.state())) {
                if (image.objectKey() != null
                        && key != null
                        && !Objects.equals(key, image.objectKey()))
                    throw BusinessException.error(ErrorCode.CONFLICT);
                if (checked == null) return retry(index, item, "IMAGE_NOT_READABLE");
                if (instance != null
                        && (!instance.equals(checked.instanceId())
                                || !Objects.equals(bucket, checked.bucket())
                                || !Objects.equals(key, checked.key())))
                    throw BusinessException.error(ErrorCode.CONFLICT);
                instance = checked.instanceId();
                bucket = checked.bucket();
                key = checked.key();
            }
            if (revisions.finish(id, item.revision(), previousState, image, instance, bucket, key)
                    != 1) throw BusinessException.error(ErrorCode.CONFLICT);
        }
        revisions.append(id, item.revision(), item.operation(), hash, acceptedAt);
        return new Ack(
                index, id, item.revision(), "ACCEPTED", null, PlatformTime.toInstant(acceptedAt));
    }

    private static Ack retry(int index, Item item, String code) {
        return new Ack(index, item.eventId().toString(), item.revision(), "RETRY", code, null);
    }
}
