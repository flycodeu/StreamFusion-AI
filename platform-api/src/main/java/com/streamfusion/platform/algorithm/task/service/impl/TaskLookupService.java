package com.streamfusion.platform.algorithm.task.service.impl;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.streamfusion.platform.algorithm.task.mapper.AlgorithmTaskMapper;
import com.streamfusion.platform.algorithm.task.mapper.TaskAssignmentMapper;
import com.streamfusion.platform.algorithm.task.mapper.TaskListMapper;
import com.streamfusion.platform.algorithm.task.mapper.TaskListMapper.TaskSummaryRow;
import com.streamfusion.platform.algorithm.task.mapper.TaskOperationMapper;
import com.streamfusion.platform.algorithm.task.pojo.dto.TaskConfigDto;
import com.streamfusion.platform.algorithm.task.pojo.entity.AlgorithmTaskEntity;
import com.streamfusion.platform.algorithm.task.pojo.vo.SourceHealthVo;
import com.streamfusion.platform.algorithm.task.pojo.vo.TaskDetailVo;
import com.streamfusion.platform.algorithm.task.pojo.vo.TaskOperationReceiptVo;
import com.streamfusion.platform.algorithm.task.pojo.vo.TaskRunVo;
import com.streamfusion.platform.algorithm.task.pojo.vo.TaskSummaryVo;
import com.streamfusion.platform.camera.scope.CameraAccessService.Actor;
import com.streamfusion.platform.common.exception.BusinessException;
import com.streamfusion.platform.common.exception.ErrorCode;
import com.streamfusion.platform.common.util.PlatformTime;
import java.time.Clock;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

@Service
@RequiredArgsConstructor
class TaskLookupService {
    private final TaskOperationMapper operationMapper;
    private final AlgorithmTaskMapper taskMapper;
    private final TaskAssignmentMapper assignmentMapper;

    private final TaskAccess access;
    private final TaskDocuments docs;
    private final TaskPublication publication;
    private final TaskListMapper lists;
    private final Clock clock;

    static <T> T one(List<T> rows) {
        if (rows.isEmpty()) throw BusinessException.error(ErrorCode.NOT_FOUND);
        return rows.getFirst();
    }

    AlgorithmTaskEntity task(long id, boolean lock) {
        var row =
                lock
                        ? taskMapper.selectOne(
                                Wrappers.<AlgorithmTaskEntity>lambdaQuery()
                                        .eq(AlgorithmTaskEntity::getId, id)
                                        .last("FOR UPDATE"))
                        : taskMapper.selectById(id);
        if (row == null) throw BusinessException.error(ErrorCode.NOT_FOUND);
        return row;
    }

    AlgorithmTaskEntity lockForEdit(long id, Actor actor) {
        var row = task(id, true);
        if ("DELETED".equals(row.getDesiredState()))
            throw BusinessException.error(ErrorCode.NOT_FOUND);
        access.cameras().requireVisible(row.getCameraId(), actor);
        return row;
    }

    AlgorithmTaskEntity row(long id, Actor actor, boolean includeDeleted) {
        var r = task(id, false);
        if (!includeDeleted && r.getDesiredState().equals("DELETED"))
            throw BusinessException.error(ErrorCode.NOT_FOUND);
        access.cameras().requireVisible(r.getCameraId(), actor);
        return r;
    }

    List<TaskSummaryVo> enrich(List<TaskSummaryRow> rows) {
        var draftIds =
                rows.stream()
                        .filter(r -> "0".equals(r.publishedVersion()))
                        .map(r -> Long.parseLong(r.id()))
                        .toList();
        var draftNames = new HashMap<String, Map<String, String>>();
        if (!draftIds.isEmpty()) {
            for (var ref : lists.scenarioBindings(draftIds)) {
                draftNames
                        .computeIfAbsent(ref.taskId(), k -> new LinkedHashMap<>())
                        .put(ref.bindingId(), ref.scenarioName());
            }
        }
        return rows.stream()
                .map(row -> summary(row, draftNames.getOrDefault(row.id(), Map.of())))
                .toList();
    }

    private TaskSummaryVo summary(TaskSummaryRow row, Map<String, String> draftNames) {
        boolean published = !"0".equals(row.publishedVersion());
        var config =
                !published && (row.displayJson() == null || row.displayJson().isBlank())
                        ? docs.json().createObjectNode()
                        : docs.readSnapshotObject(row.displayJson());
        List<String> scenes =
                !published && config.path("scenarios").isEmpty()
                        ? List.copyOf(draftNames.values())
                        : config.path("scenarios")
                                .valueStream()
                                .map(
                                        binding ->
                                                published
                                                        ? binding.path("scenarioName").asText()
                                                        : draftNames.get(
                                                                binding.path("taskScenarioId")
                                                                        .asText()))
                                .filter(Objects::nonNull)
                                .toList();
        return new TaskSummaryVo(
                row.id(),
                published ? config.path("taskName").asText() : row.name(),
                row.cameraId(),
                published ? config.at("/camera/cameraName").asText() : row.cameraName(),
                (published ? config.at("/camera/streamProfileId") : config.path("streamProfileId"))
                        .asText(null),
                (published
                                ? config.at("/runtime/preview/annotatedMode")
                                : config.path("previewPolicy"))
                        .asText(null),
                row.version(),
                row.publishedVersion(),
                row.appliedVersion(),
                row.desiredState(),
                row.actualState(),
                row.reason(),
                row.observedAt(),
                scenes,
                config.path("runMode").asText(null),
                config.at("/schedule/mode").asText(null),
                docs.json()
                        .convertValue(
                                config.get("inferenceResolution"), TaskConfigDto.Resolution.class),
                row.sourceHealthJson() == null
                        ? null
                        : docs.read(row.sourceHealthJson(), SourceHealthVo.class)
                                .at(PlatformTime.nowMicros(clock)));
    }

    TaskDetailVo detail(long id, Actor actor) {
        var row = row(id, actor, false);
        var summary = enrich(List.of(lists.summary(id, PlatformTime.nowMicros(clock)))).getFirst();
        var draft = docs.readDraft(row.getDraftJson());
        return new TaskDetailVo(summary, draft, publication.bindings(draft));
    }

    List<TaskRunVo> runs(long id) {
        return assignmentMapper.history(id, PlatformTime.nowMicros(clock));
    }

    TaskOperationReceiptVo replay(Actor user, String op, String digest) {
        var stored = operationMapper.operation(user.userId(), op);
        if (stored == null) return null;
        row(stored.taskId(), user, true);
        access.cameras().requireVisible(stored.cameraId(), user);
        if (stored.previousCameraId() != null)
            access.cameras().requireVisible(stored.previousCameraId(), user);
        if (digest != null && !digest.equals(stored.requestSha256()))
            throw BusinessException.error(ErrorCode.CONFLICT);
        return docs.read(stored.responseJson(), TaskOperationReceiptVo.class);
    }
}
