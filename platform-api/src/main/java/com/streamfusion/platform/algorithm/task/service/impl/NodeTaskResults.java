package com.streamfusion.platform.algorithm.task.service.impl;

import static com.streamfusion.platform.algorithm.task.service.impl.TaskLookupService.one;

import com.fasterxml.jackson.databind.node.ObjectNode;
import com.streamfusion.platform.algorithm.task.mapper.AlgorithmTaskMapper;
import com.streamfusion.platform.algorithm.task.mapper.TaskAssignmentMapper;
import com.streamfusion.platform.algorithm.task.mapper.TaskResultMapper;
import com.streamfusion.platform.algorithm.task.pojo.dto.NodeDetectionDto;
import com.streamfusion.platform.algorithm.task.pojo.dto.TaskConfigDto;
import com.streamfusion.platform.algorithm.task.pojo.entity.TaskResultEntity;
import com.streamfusion.platform.camera.group.CameraGroupHistory;
import com.streamfusion.platform.common.exception.BusinessException;
import com.streamfusion.platform.common.exception.ErrorCode;
import com.streamfusion.platform.common.util.PlatformTime;
import com.streamfusion.platform.common.validation.DecimalInput;
import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Objects;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

@Component
@RequiredArgsConstructor
public class NodeTaskResults {
    private final TaskDocuments docs;
    private final CameraGroupHistory groupHistory;
    private final Clock clock;
    private final AlgorithmTaskMapper taskMapper;
    private final TaskResultMapper resultMapper;
    private final TaskAssignmentMapper assignmentMapper;

    private final TaskLookupService lookup;

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public void record(String node, UUID instance, NodeDetectionDto e) {
        long assignmentId = DecimalInput.id(e.assignmentId(), "assignmentId");
        long task =
                TaskLookupService.one(
                        assignmentMapper.eventOwner(
                                assignmentId, e.taskVersion(), node, instance.toString()));
        lookup.task(task, true);
        var source =
                one(
                        assignmentMapper.eventAuthority(
                                task, e.assignmentId(), e.taskVersion(), e.runId()));
        var observed = PlatformTime.ofInstant(e.observedAt()).truncatedTo(ChronoUnit.MICROS);
        var until = source.leaseUntil();
        if (source.started() == null || until == null) throw TaskRules.invalid("runId");
        if (source.stopped() != null && source.stopped().isBefore(until)) until = source.stopped();
        if (observed.isBefore(source.started())
                || !observed.isBefore(until)
                || observed.isAfter(PlatformTime.nowMicros(clock)))
            throw TaskRules.invalid("observedAt");
        var spec = docs.read(source.spec(), ObjectNode.class);
        var plan = docs.json().convertValue(spec.get("schedule"), TaskConfigDto.Schedule.class);
        if (ObservationCalendar.observations(
                        plan,
                        Instant.parse(spec.path("scheduleAnchor").asText()),
                        e.observedAt(),
                        e.observedAt().plusNanos(1))
                .isEmpty()) throw TaskRules.invalid("observedAt");
        var binding =
                spec.withArray("scenarios")
                        .valueStream()
                        .filter(s -> e.bindingId().equals(s.path("taskScenarioId").asText()))
                        .findFirst()
                        .orElseThrow(() -> TaskRules.invalid("bindingId"));
        var policy = binding.path("evidence");
        if (e.evidenceRef() != null
                && !policy.path("saveRawImage").asBoolean()
                && !policy.path("saveAnnotatedImage").asBoolean()
                && policy.path("preRecordSeconds").asInt() == 0
                && policy.path("postRecordSeconds").asInt() == 0)
            throw TaskRules.invalid("evidenceRef");
        String evidence = e.evidenceRef() == null ? null : e.evidenceRef().toString();
        var previous = resultMapper.selectById(e.eventId().toString());
        if (previous == null) {
            var result = new TaskResultEntity();
            result.setEventId(e.eventId().toString());
            result.setAssignmentId(assignmentId);
            result.setTaskVersion(e.taskVersion());
            result.setBindingId(e.bindingId());
            result.setObservedAt(observed);
            result.setEvidenceRef(evidence);
            result.setTaskName(spec.path("taskName").asText());
            result.setCameraName(spec.path("camera").path("cameraName").asText());
            result.setScenarioName(binding.path("scenarioName").asText());
            result.setScenarioCode(binding.path("scenarioCode").asText());
            result.setRunMode(spec.path("runMode").asText());
            var path = groupHistory.pathAt(spec.path("camera").path("deviceId").asLong(), observed);
            if (!path.isEmpty()) {
                result.setGroupId(path.getLast());
                result.setRootGroupId(path.getFirst());
                result.setGroupPathJson(docs.encode(path.stream().map(String::valueOf).toList()));
            }
            resultMapper.insert(result);
        } else if (previous.getAssignmentId() != assignmentId
                || previous.getTaskVersion() != e.taskVersion()
                || !previous.getBindingId().equals(e.bindingId())
                || !Objects.equals(previous.getEvidenceRef(), evidence)
                || !observed.equals(previous.getObservedAt()))
            throw BusinessException.error(ErrorCode.CONFLICT);
        taskMapper.recordCurrentObservation(observed, task, e.assignmentId(), e.taskVersion());
    }
}
