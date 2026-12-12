package com.streamfusion.platform.algorithm.task.service.impl;

import com.baomidou.mybatisplus.core.toolkit.IdWorker;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.streamfusion.platform.algorithm.result.RecognitionImageService;
import com.streamfusion.platform.algorithm.result.ResultSearch;
import com.streamfusion.platform.algorithm.task.mapper.AlgorithmTaskMapper;
import com.streamfusion.platform.algorithm.task.mapper.TaskAssignmentMapper;
import com.streamfusion.platform.algorithm.task.mapper.TaskListMapper;
import com.streamfusion.platform.algorithm.task.mapper.TaskListMapper.CameraOption;
import com.streamfusion.platform.algorithm.task.mapper.TaskOperationMapper;
import com.streamfusion.platform.algorithm.task.mapper.TaskVersionMapper;
import com.streamfusion.platform.algorithm.task.pojo.dto.TaskConfigDto;
import com.streamfusion.platform.algorithm.task.pojo.dto.TaskEditDto;
import com.streamfusion.platform.algorithm.task.pojo.dto.TaskPublishDto;
import com.streamfusion.platform.algorithm.task.pojo.dto.TaskQueryDto;
import com.streamfusion.platform.algorithm.task.pojo.entity.AlgorithmTaskEntity;
import com.streamfusion.platform.algorithm.task.pojo.entity.TaskOperationEntity;
import com.streamfusion.platform.algorithm.task.pojo.entity.TaskVersionEntity;
import com.streamfusion.platform.algorithm.task.pojo.vo.TaskDetailVo;
import com.streamfusion.platform.algorithm.task.pojo.vo.TaskNodeOptionVo;
import com.streamfusion.platform.algorithm.task.pojo.vo.TaskOperationReceiptVo;
import com.streamfusion.platform.algorithm.task.pojo.vo.TaskOperationVo;
import com.streamfusion.platform.algorithm.task.pojo.vo.TaskPageVo;
import com.streamfusion.platform.algorithm.task.pojo.vo.TaskPublishedVersionVo;
import com.streamfusion.platform.algorithm.task.pojo.vo.TaskResultVo;
import com.streamfusion.platform.algorithm.task.pojo.vo.TaskRunVo;
import com.streamfusion.platform.algorithm.task.pojo.vo.TaskScenarioOptionVo;
import com.streamfusion.platform.algorithm.task.pojo.vo.TaskValidationVo;
import com.streamfusion.platform.algorithm.task.service.TaskService;
import com.streamfusion.platform.audit.pojo.dto.AuditContextDto;
import com.streamfusion.platform.audit.service.AuditService;
import com.streamfusion.platform.camera.group.CameraGroupTree;
import com.streamfusion.platform.camera.group.mapper.CameraGroupMapper;
import com.streamfusion.platform.common.exception.BusinessException;
import com.streamfusion.platform.common.exception.ErrorCode;
import com.streamfusion.platform.common.pojo.dto.PageQueryDto;
import com.streamfusion.platform.common.pojo.vo.PageResultVo;
import com.streamfusion.platform.common.util.PlatformTime;
import com.streamfusion.platform.common.util.SqlPatterns;
import com.streamfusion.platform.common.validation.DecimalInput;
import java.time.Clock;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
@Transactional(readOnly = true)
public class TaskServiceImpl implements TaskService {
    private final TaskAccess access;
    private final TaskDocuments docs;
    private final Clock clock;
    private final TaskVersionMapper versionMapper;
    private final TaskOperationMapper operationMapper;
    private final AlgorithmTaskMapper taskMapper;
    private final TaskAssignmentMapper assignmentMapper;

    private final TaskLookupService lookup;
    private final TaskListMapper lists;
    private final CameraGroupMapper cameraGroups;
    private final TaskPublication publication;
    private final TaskAssignments nodes;
    private final AuditService audit;
    private final RecognitionImageService images;

    private static String search(String value) {
        if (value == null || value.isBlank()) return null;
        if (value.length() > 160) throw TaskRules.invalid("keyword");
        return SqlPatterns.escapeLike(value.strip());
    }

    @Override
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public TaskPageVo list(TaskQueryDto filter) {
        var p = filter.toPage();
        var actor = access.actor(false);
        var tree =
                filter.getGroupId() == null ? null : new CameraGroupTree(cameraGroups.allBounded());
        var visible =
                tree == null
                        ? access.cameras().visibility(actor)
                        : access.cameras().visibility(actor, tree);
        var groupIds =
                tree == null
                        ? null
                        : tree.descendants(
                                List.of(DecimalInput.id(filter.getGroupId(), "groupId")));
        var f =
                new TaskQueryDto(
                        search(filter.getKeyword()),
                        filter.getCameraId(),
                        null,
                        filter.getScenarioId(),
                        search(filter.getCameraName()),
                        search(filter.getScenarioName()),
                        filter.getDesired(),
                        filter.getActual(),
                        filter.getNodeId());
        var now = PlatformTime.nowMicros(clock);
        var count = lists.count(visible, f, groupIds, now);
        return new TaskPageVo(
                lookup.enrich(lists.list(visible, f, groupIds, now, filter.getSize(), p.offset())),
                filter.getPage(),
                filter.getSize(),
                count.taskCount(),
                count.runningCount());
    }

    @Override
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public PageResultVo<CameraOption> cameraOptions(
            CameraOptionKind kind, String parentId, String keyword, PageQueryDto page) {
        var actor = access.actor(false);
        var window = page.toPage();
        var now = PlatformTime.nowMicros(clock);
        var query = keyword == null ? "" : keyword.strip().toLowerCase(Locale.ROOT);
        if (query.length() > 160) throw TaskRules.invalid("keyword");
        if (kind == CameraOptionKind.CAMERA) {
            var visible = access.cameras().visibility(actor);
            Long parent =
                    parentId == null
                            ? null
                            : "0".equals(parentId)
                                    ? Long.valueOf(0)
                                    : Long.valueOf(DecimalInput.id(parentId, "parentId"));
            var pattern = query.isEmpty() ? null : SqlPatterns.containsPattern(query);
            return new PageResultVo<>(
                    lists.cameraOptions(
                            visible, now, parent, pattern, page.getSize(), window.offset()),
                    page.getPage(),
                    page.getSize(),
                    lists.cameraCount(visible, parent, pattern));
        }
        var tree = new CameraGroupTree(cameraGroups.allBounded());
        var counts = new HashMap<Long, long[]>();
        for (var group : lists.groupCounts(access.cameras().visibility(actor, tree), now)) {
            for (long ancestor : tree.ancestors(group.groupId())) {
                var count = counts.computeIfAbsent(ancestor, ignored -> new long[2]);
                count[0] += group.taskCount();
                count[1] += group.runningCount();
            }
        }
        var options =
                tree.all().stream()
                        .filter(g -> counts.containsKey(g.getId()))
                        .filter(g -> g.getName().toLowerCase(Locale.ROOT).contains(query))
                        .map(
                                g -> {
                                    var count = counts.get(g.getId());
                                    return new CameraOption(
                                            g.getId().toString(),
                                            g.getName(),
                                            Objects.toString(g.getParentId(), null),
                                            count[0],
                                            count[1]);
                                })
                        .toList();
        return new PageResultVo<>(
                options.stream().skip(window.offset()).limit(page.getSize()).toList(),
                page.getPage(),
                page.getSize(),
                options.size());
    }

    @Override
    public List<TaskScenarioOptionVo> scenes(String keyword, int page, int size) {
        var p = new PageQueryDto(page, size).toPage();
        access.actor(false);
        return publication.scenes(
                "%" + Objects.toString(search(keyword), "") + "%", size, p.offset());
    }

    @Override
    public List<TaskNodeOptionVo> nodes() {
        access.actor(false);
        return nodes.options();
    }

    @Override
    public TaskDetailVo get(long id) {
        return lookup.detail(id, access.actor(false));
    }

    @Override
    public TaskValidationVo validate(long id) {
        var detail = get(id);
        var check = publication.check(detail.draft());
        long previous = Long.parseLong(detail.task().publishedVersion());
        if (previous == 0 || !check.issues().isEmpty()) return check;
        var prior = docs.readSnapshot(versionMapper.configuration(id, previous));
        return new TaskValidationVo(
                check.issues(),
                check.effective(),
                check.configurationDigest(),
                publication.inheritedChanges(prior, check.effective()));
    }

    @Override
    public List<TaskPublishedVersionVo> versions(long id) {
        lookup.row(id, access.actor(false), false);
        return versionMapper.versions(id).stream()
                .map(
                        v ->
                                new TaskPublishedVersionVo(
                                        Long.toString(v.taskVersion()),
                                        v.publishedAt(),
                                        docs.readSnapshot(v.configJson())))
                .toList();
    }

    @Override
    public List<TaskRunVo> runs(long id) {
        lookup.row(id, access.actor(false), false);
        return lookup.runs(id);
    }

    @Override
    public TaskOperationVo operation(UUID key) {
        var actor = access.actor(false);
        var receipt = lookup.replay(actor, key.toString(), null);
        if (receipt == null) throw BusinessException.error(ErrorCode.NOT_FOUND);
        var row = lookup.row(Long.parseLong(receipt.taskId()), actor, true);
        return new TaskOperationVo(
                receipt, lists.summary(row.getId(), PlatformTime.nowMicros(clock)).actualState());
    }

    @Override
    public PageResultVo<TaskResultVo> results(Long id, int page, int size) {
        var p = new PageQueryDto(page, size).toPage();
        var v = access.cameras().visibility(access.actor(false));
        return new PageResultVo<>(
                lists.results(v, id, ResultSearch.evidenceTimeoutCutoff(clock), size, p.offset()),
                page,
                size,
                lists.resultCount(v, id));
    }

    @Override
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    public ResponseEntity<byte[]> resultImage(UUID eventId) {
        return images.image(eventId, access.actor(false));
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    @Override
    public TaskOperationReceiptVo create(UUID key, TaskConfigDto draft, AuditContextDto context) {
        return write(null, "create", key, null, draft, null, context);
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    @Override
    public TaskOperationReceiptVo edit(
            long id, UUID key, TaskEditDto edit, AuditContextDto context) {
        return write(id, "draft", key, edit.version(), edit.draft(), null, context);
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    @Override
    public TaskOperationReceiptVo publish(
            long id, UUID key, TaskPublishDto input, AuditContextDto context) {
        return write(
                id, "publish", key, input.version(), null, input.configurationDigest(), context);
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    @Override
    public TaskOperationReceiptVo start(
            long id, UUID key, String version, AuditContextDto context) {
        return write(id, "start", key, version, null, null, context);
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    @Override
    public TaskOperationReceiptVo stop(long id, UUID key, String version, AuditContextDto context) {
        return write(id, "stop", key, version, null, null, context);
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    @Override
    public TaskOperationReceiptVo delete(
            long id, UUID key, String version, AuditContextDto context) {
        return write(id, "delete", key, version, null, null, context);
    }

    private TaskOperationReceiptVo write(
            Long id,
            String action,
            UUID operationId,
            String version,
            TaskConfigDto draft,
            String expectedDigest,
            AuditContextDto context) {
        var actor = access.actor(true);
        var digest =
                TaskDocuments.digest(
                        docs.encode(
                                expectedDigest == null
                                        ? Arrays.asList(id, action, version, draft)
                                        : Arrays.asList(
                                                id, action, version, draft, expectedDigest)));
        var replay = lookup.replay(actor, operationId.toString(), digest);
        if (replay != null) return replay;
        var before = id == null ? null : lookup.lockForEdit(id, actor);
        if (before != null && before.getVersion() != DecimalInput.version(version, "version"))
            throw BusinessException.error(ErrorCode.VERSION_CONFLICT);
        if (draft != null) {
            TaskRules.validate(draft);
            long camera = DecimalInput.id(draft.cameraId(), "cameraId");
            access.cameras().requireVisible(camera, actor);
            if (before != null
                    && before.getPublishedVersion() > 0
                    && camera != before.getCameraId()) throw TaskRules.invalid("cameraId");
            publication.source(draft);
            var scenes = publication.bindings(draft);
            if (scenes.stream().anyMatch(scene -> !scene.enabled())) {
                var previous =
                        before == null || before.getCameraId() != camera
                                ? List.<TaskConfigDto.Binding>of()
                                : docs.readDraft(before.getDraftJson()).scenarios();
                for (int i = 0; i < scenes.size(); i++) {
                    var binding = draft.scenarios().get(i);
                    if (!scenes.get(i).enabled()
                            && previous.stream()
                                    .noneMatch(
                                            old ->
                                                    old.taskScenarioId()
                                                                    .equals(
                                                                            binding
                                                                                    .taskScenarioId())
                                                            && old.scenarioId()
                                                                    .equals(binding.scenarioId())))
                        throw TaskRules.invalid("scenarioId");
                }
            }
            Long profileId =
                    draft.streamProfileId() == null
                            ? null
                            : DecimalInput.id(draft.streamProfileId(), "streamProfileId");
            if (before == null) {
                id = IdWorker.getId();
                var task = new AlgorithmTaskEntity();
                task.setId(id);
                task.setCameraId(camera);
                task.setStreamProfileId(profileId);
                task.setName(draft.name());
                task.setDraftJson(docs.encodeDraft(draft));
                task.setDesiredState("DRAFT");
                task.setActualState("STOPPED");
                task.setCreatedBy(actor.userId());
                task.setUpdatedBy(actor.userId());
                task.setUpdatedAt(PlatformTime.nowMicros(clock));
                taskMapper.insert(task);
            } else {
                taskMapper.update(
                        Wrappers.<AlgorithmTaskEntity>lambdaUpdate()
                                .eq(AlgorithmTaskEntity::getId, id)
                                .set(AlgorithmTaskEntity::getCameraId, camera)
                                .set(AlgorithmTaskEntity::getStreamProfileId, profileId)
                                .set(AlgorithmTaskEntity::getName, draft.name())
                                .set(AlgorithmTaskEntity::getDraftJson, docs.encodeDraft(draft)));
            }
            replaceScenarioReferences(id, 0, draft);
        } else {
            switch (action) {
                case "publish" -> publish(before, actor.userId(), expectedDigest);
                case "start" -> start(before);
                case "stop", "delete" -> stop(before, action.equals("delete"));
                default -> throw TaskRules.invalid("action");
            }
        }
        if (before != null)
            taskMapper.incrementVersion(actor.userId(), PlatformTime.nowMicros(clock), id);
        var after = lookup.row(id, actor, true);
        var receipt =
                new TaskOperationReceiptVo(
                        operationId.toString(),
                        id.toString(),
                        Long.toString(after.getVersion()),
                        after.getDesiredState(),
                        after.getActualState());
        operationMapper.saveOperation(
                new TaskOperationEntity(
                        actor.userId(),
                        operationId.toString(),
                        id,
                        after.getCameraId(),
                        before == null ? null : before.getCameraId(),
                        digest,
                        docs.encode(receipt),
                        PlatformTime.nowMicros(clock)));
        audit.record(
                actor.userId(),
                "ALGO_TASK",
                id,
                "TASK_" + action.toUpperCase(Locale.ROOT).replace('-', '_'),
                "SUCCESS",
                null,
                context,
                Map.of("afterVersion", receipt.version(), "operationId", receipt.operationId()));
        return receipt;
    }

    private void replaceScenarioReferences(long task, long version, TaskConfigDto c) {
        taskMapper.deleteReferences(task, version);
        if (!c.scenarios().isEmpty()) taskMapper.insertReferences(task, version, c.scenarios());
    }

    private void publish(AlgorithmTaskEntity row, long actor, String expectedDigest) {
        var c = docs.readDraft(row.getDraftJson());
        var check = publication.check(c);
        if (!check.issues().isEmpty()) {
            String path = check.issues().getFirst().path();
            String field = path == null ? "" : path.replaceFirst("[^A-Za-z0-9_].*$", "");
            throw TaskRules.invalid(
                    field.matches("[A-Za-z][A-Za-z0-9_]{0,63}") ? field : "scenarios");
        }
        if (expectedDigest != null && !expectedDigest.equals(check.configurationDigest()))
            throw BusinessException.error(ErrorCode.VERSION_CONFLICT);
        var config = (ObjectNode) check.effective();
        if (row.getPublishedVersion() > 0
                && "RUNNING".equals(row.getDesiredState())
                && Set.of("RUNNING", "PENDING_SYNC", "STARTING", "WAITING_NODE")
                        .contains(row.getActualState())) {
            var published =
                    docs.readSnapshotObject(
                            versionMapper.configuration(row.getId(), row.getPublishedVersion()));
            published.remove("scheduleAnchor");
            if (published.equals(config)) return;
        }
        long version = row.getPublishedVersion() + 1;
        config.put("scheduleAnchor", clock.instant().toString());
        versionMapper.publishVersion(
                new TaskVersionEntity(
                        row.getId(),
                        version,
                        row.getCameraId(),
                        DecimalInput.id(c.streamProfileId(), "streamProfileId"),
                        c.targetNodeId(),
                        docs.encode(config),
                        actor,
                        PlatformTime.nowMicros(clock)));
        replaceScenarioReferences(row.getId(), version, c);
        nodes.dispatch(row, version, config, false);
        taskMapper.markPublished(version, row.getId());
    }

    private void start(AlgorithmTaskEntity row) {
        if (row.getPublishedVersion() == 0 || !row.getDesiredState().equals("STOPPED"))
            throw BusinessException.error(ErrorCode.CONFLICT);
        var config =
                docs.readSnapshotObject(
                        versionMapper.configuration(row.getId(), row.getPublishedVersion()));
        if (config.withArray("scenarios")
                .valueStream()
                .anyMatch(scene -> "mock-1".equals(scene.path("parameterRevision").asText())))
            throw TaskRules.invalid("publishedVersion");
        var camera = config.path("camera");
        publication.requireAvailable(
                camera.path("cameraId").asText(), camera.path("streamProfileId").asText());
        if (taskMapper.disabledScenes(row.getId(), row.getPublishedVersion()) > 0)
            throw TaskRules.invalid("scenarioId");
        nodes.dispatch(row, row.getPublishedVersion(), config, true);
        taskMapper.markStarted(row.getId());
    }

    private void stop(AlgorithmTaskEntity row, boolean deleting) {
        if (!deleting && !"RUNNING".equals(row.getDesiredState()))
            throw BusinessException.error(ErrorCode.CONFLICT);
        nodes.revoke(row.getId());
        String actual =
                assignmentMapper.pendingRevocations(row.getId(), PlatformTime.nowMicros(clock)) > 0
                        ? "STOPPING"
                        : "STOPPED";
        taskMapper.markStopped(deleting ? "DELETED" : "STOPPED", actual, row.getId());
        if (deleting) {
            taskMapper.deleteReferences(row.getId(), 0);
            taskMapper.discardDraft(row.getId());
        }
    }
}
