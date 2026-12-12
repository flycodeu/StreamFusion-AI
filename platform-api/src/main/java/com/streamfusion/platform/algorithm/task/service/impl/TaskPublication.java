package com.streamfusion.platform.algorithm.task.service.impl;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.streamfusion.platform.algorithm.catalog.mapper.ScenarioMapper;
import com.streamfusion.platform.algorithm.catalog.pojo.entity.ScenarioEntity;
import com.streamfusion.platform.algorithm.catalog.service.ScenarioParameterService;
import com.streamfusion.platform.algorithm.task.pojo.dto.TaskConfigDto;
import com.streamfusion.platform.algorithm.task.pojo.dto.TaskConfigDto.RegionMode;
import com.streamfusion.platform.algorithm.task.pojo.dto.TaskConfigDto.ScheduleMode;
import com.streamfusion.platform.algorithm.task.pojo.vo.TaskScenarioOptionVo;
import com.streamfusion.platform.algorithm.task.pojo.vo.TaskValidationIssueVo;
import com.streamfusion.platform.algorithm.task.pojo.vo.TaskValidationVo;
import com.streamfusion.platform.camera.device.service.CameraPreviewCatalog;
import com.streamfusion.platform.camera.scope.mapper.CameraScopeMapper;
import com.streamfusion.platform.common.validation.DecimalInput;
import com.streamfusion.platform.nodes.AlgorithmNodeTokenStore;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

@Component
@RequiredArgsConstructor
class TaskPublication {
    private final ScenarioMapper scenarioMapper;

    private final CameraPreviewCatalog catalog;
    private final CameraScopeMapper scopes;
    private final TaskDocuments docs;
    private final ScenarioParameterService parameters;
    private final AlgorithmNodeTokenStore tokenStore;
    private final TaskSourceConnection sources;

    // Compare in the configured unit. Taking the reciprocal twice shifts exact boundaries.
    private static int compareFrameSpan(
            TaskConfigDto.Sampling sampling, int frames, double seconds) {
        var steps = BigDecimal.valueOf(frames - 1L);
        var value = BigDecimal.valueOf(sampling.value());
        var time = BigDecimal.valueOf(seconds);
        return sampling.mode() == TaskConfigDto.SampleMode.FPS
                ? steps.compareTo(time.multiply(value))
                : steps.multiply(value).compareTo(time);
    }

    private TaskScenarioOptionVo scene(ScenarioEntity row) {
        var contract = parameters.resolve(row.getScenarioCode(), row.getDefaultsJson());
        return new TaskScenarioOptionVo(
                row.getId().toString(),
                row.getScenarioCode(),
                row.getName(),
                row.getEnabled(),
                contract.parameterRevision(),
                contract.defaults());
    }

    List<TaskScenarioOptionVo> scenes(String keyword, int size, long offset) {
        return scenarioMapper.sceneOptions(keyword, size, offset).stream()
                .map(this::scene)
                .toList();
    }

    List<TaskScenarioOptionVo> bindings(TaskConfigDto c) {
        var ids =
                c.scenarios().stream()
                        .map(b -> DecimalInput.id(b.scenarioId(), "scenarioId"))
                        .distinct()
                        .toList();
        if (ids.isEmpty()) return List.of();
        var found = new HashMap<String, TaskScenarioOptionVo>();
        scenarioMapper.scenesById(ids).stream().map(this::scene).forEach(s -> found.put(s.id(), s));
        if (found.size() != ids.size()) throw TaskRules.invalid("scenarioId");
        return c.scenarios().stream()
                .map(b -> found.get(Long.toString(DecimalInput.id(b.scenarioId(), "scenarioId"))))
                .toList();
    }

    CameraPreviewCatalog.Channel source(TaskConfigDto c) {
        return requireAvailable(c.cameraId(), c.streamProfileId());
    }

    CameraPreviewCatalog.Channel requireAvailable(String cameraId, String profileId) {
        var channel = catalog.channel(cameraId);
        if (scopes.enabledOwner(DecimalInput.id(cameraId, "cameraId")) != 1)
            throw TaskRules.invalid("cameraId");
        if (profileId != null
                && channel.profiles().stream()
                        .noneMatch(
                                p ->
                                        p.enabled()
                                                && p.configured()
                                                && p.streamProfileId().equals(profileId)))
            throw TaskRules.invalid("streamProfileId");
        return channel;
    }

    TaskValidationVo check(TaskConfigDto c) {
        TaskRules.validate(c);
        var channel = source(c);
        var issues = new ArrayList<TaskValidationIssueVo>();
        var effective = docs.json().createObjectNode();
        effective.put("taskName", c.name());
        effective.put("runMode", c.runMode().name());
        effective.put("targetNodeId", c.targetNodeId());
        var camera = effective.putObject("camera");
        camera.put("deviceId", channel.deviceId());
        camera.put("deviceName", channel.deviceName());
        camera.put("cameraId", channel.channelId());
        camera.put("cameraName", channel.name());
        camera.put("streamProfileId", c.streamProfileId());
        if (c.targetNodeId() != null) {
            if (!tokenStore.isAuthorizedNode(c.targetNodeId())) {
                issues.add(new TaskValidationIssueVo("targetNodeId", "指定节点未获接入授权，请选择其他节点或自动分配"));
            } else if (c.streamProfileId() != null
                    && !tokenStore.isCredentialedStreamAllowed(c.targetNodeId())) {
                var source = sources.current(camera);
                if (source != null && source.forwardsCredentials())
                    issues.add(
                            new TaskValidationIssueVo(
                                    "targetNodeId", "该码流需要转发相机凭据，请选择允许接收凭据的节点或自动分配"));
            }
        }
        if (c.streamProfileId() == null)
            issues.add(new TaskValidationIssueVo("streamProfileId", "请选择用于分析的码流"));
        else {
            var profile =
                    channel.profiles().stream()
                            .filter(p -> p.streamProfileId().equals(c.streamProfileId()))
                            .findFirst()
                            .orElseThrow();
            camera.put("streamUsage", profile.usage());
            camera.put("streamRef", "profile-" + profile.streamProfileId());
            if (profile.width() != null && profile.height() != null)
                camera.putObject("sourceResolution")
                        .put("width", profile.width())
                        .put("height", profile.height());
            else camera.putNull("sourceResolution");
            if (c.referenceFrame() != null
                    && profile.width() != null
                    && profile.height() != null
                    && (long) c.referenceFrame().width() * profile.height()
                            != (long) c.referenceFrame().height() * profile.width())
                issues.add(
                        new TaskValidationIssueVo("referenceFrame", "参考帧宽高比与码流档案不一致，请核实码流档案并重新画区"));
        }
        camera.set("referenceFrame", docs.json().valueToTree(c.referenceFrame()));
        effective.set("schedule", docs.json().valueToTree(c.schedule()));
        effective.put("timezone", ObservationCalendar.ZONE.getId());
        effective.set(
                "defaultRegions", docs.json().valueToTree(TaskRules.clockwise(c.defaultRegions())));
        effective.set("inferenceResolution", docs.json().valueToTree(c.inferenceResolution()));
        var runtime = effective.putObject("runtime");
        var preview = runtime.putObject("preview");
        preview.put("rawEnabled", false);
        preview.put("annotatedMode", c.previewPolicy().name());
        preview.put("width", 1280);
        preview.put("height", 720);
        preview.put("outputFps", 10);
        runtime.set("evidence", docs.evidence(c.evidence()));
        var scenarios = effective.putArray("scenarios");
        var overrides = effective.putObject("parameterOverrides");
        var selections = effective.putObject("parameterSelections");
        var catalogRows = bindings(c);
        if (c.scenarios().isEmpty())
            issues.add(new TaskValidationIssueVo("scenarios", "至少选择一个已启用场景"));
        Boolean recordingAllowed = null;
        for (int i = 0; i < c.scenarios().size(); i++) {
            var b = c.scenarios().get(i);
            var s = catalogRows.get(i);
            String path = "scenarios[" + i + "]";
            if (!s.enabled()) issues.add(new TaskValidationIssueVo(path, "场景已停用：" + s.name()));
            var defaults = s.defaults();
            selections.set(
                    b.taskScenarioId(),
                    docs.json()
                            .valueToTree(
                                    List.of(
                                            "confidence",
                                            "holdSeconds",
                                            "cooldownSeconds",
                                            "hitRule")));
            var sampling = b.sampling() == null ? c.sampling() : b.sampling();
            var entry = scenarios.addObject();
            entry.put("taskScenarioId", b.taskScenarioId());
            entry.put("scenarioCode", s.scenarioCode());
            entry.put("scenarioName", s.name());
            entry.put("inferFps", sampling.fps());
            entry.put("trackFps", b.trackFps());
            var params = entry.putObject("params");
            params.put(
                    "confidence", b.confidence() != null ? b.confidence() : defaults.confidence());
            int hold = b.holdSeconds() != null ? b.holdSeconds() : defaults.holdSeconds();
            params.put("holdSeconds", hold);
            params.put(
                    "cooldownSeconds",
                    b.cooldownSeconds() != null ? b.cooldownSeconds() : defaults.cooldownSeconds());
            var extraOverrides =
                    b.extraOverrides() == null
                            ? java.util.Map.<String, JsonNode>of()
                            : b.extraOverrides();
            var allowed = new java.util.HashSet<String>();
            for (var d : defaults.extras()) {
                allowed.add(d.key());
                var value = extraOverrides.get(d.key());
                if (value == null || value.isNull()) value = d.defaultValue();
                if (!d.accepts(value))
                    issues.add(
                            new TaskValidationIssueVo(
                                    path + "." + d.key(), d.label() + "的类型或范围不正确"));
                else if (value != null && !value.isNull()) params.set(d.key(), value);
            }
            entry.put(
                    "parameterRevision",
                    allowed.stream().anyMatch(params::has) ? "standard-2" : "standard-1");
            if (!allowed.containsAll(extraOverrides.keySet()))
                issues.add(new TaskValidationIssueVo(path, "请移除场景未定义的扩展参数"));
            var schedule = c.schedule();
            if (schedule.mode() != ScheduleMode.CONTINUOUS) {
                boolean coversHold = hold <= ObservationCalendar.durationSeconds(schedule);
                if (schedule.observeFrames() != null) {
                    int frames = schedule.observeFrames();
                    coversHold = compareFrameSpan(sampling, frames, hold) >= 0;
                    if (compareFrameSpan(
                                    sampling,
                                    frames,
                                    ObservationCalendar.shortestFrameWindow(schedule))
                            >= 0) {
                        issues.add(
                                new TaskValidationIssueVo(
                                        path + ".sampling", "当前采样率无法在超时或下次触发前取得指定帧数"));
                    }
                }
                if (!coversHold) {
                    issues.add(
                            new TaskValidationIssueVo(path + ".holdSeconds", "单次观察时间不足以覆盖场景持续判定"));
                }
            }
            var overridden = overrides.putArray(b.taskScenarioId());
            extraOverrides.forEach(
                    (key, value) -> {
                        if (value != null && !value.isNull()) overridden.add(key);
                    });
            if (b.confidence() != null) overridden.add("confidence");
            if (b.holdSeconds() != null) overridden.add("holdSeconds");
            if (b.cooldownSeconds() != null) overridden.add("cooldownSeconds");
            if (b.hitRule() != null) overridden.add("hitRule");
            entry.put("hitRule", (b.hitRule() != null ? b.hitRule() : defaults.hitRule()).name());
            entry.set(
                    "overlapFraction",
                    docs.json()
                            .valueToTree(
                                    b.hitRule() == null
                                            ? defaults.overlapFraction()
                                            : b.overlapFraction()));
            entry.set(
                    "regions",
                    docs.json()
                            .valueToTree(
                                    TaskRules.clockwise(
                                            b.regionMode() == RegionMode.INHERIT
                                                    ? c.defaultRegions()
                                                    : b.regions())));
            var policy = b.evidence() == null ? c.evidence() : b.evidence();
            var evidence = docs.evidence(policy);
            if (policy.preRecordSeconds() > 0 || policy.postRecordSeconds() > 0) {
                if (recordingAllowed == null)
                    recordingAllowed =
                            scopes.recordingAllowed(DecimalInput.id(c.cameraId(), "cameraId")) == 1;
                if (recordingAllowed) evidence.put("recordingAuthorized", true);
                else
                    issues.add(
                            new TaskValidationIssueVo(
                                    path + ".evidence", "该通道未授权告警录像，请关闭前后录或联系超级管理员在通道基本资料中授权"));
            }
            entry.set("evidence", evidence);
        }
        return new TaskValidationVo(
                List.copyOf(issues),
                effective,
                TaskDocuments.digest(docs.encode(effective)),
                List.of());
    }

    List<String> inheritedChanges(JsonNode previous, JsonNode current) {
        var byBinding = new HashMap<String, JsonNode>();
        previous.path("scenarios")
                .forEach(s -> byBinding.put(s.path("taskScenarioId").asText(), s));
        var changes = new ArrayList<String>();
        for (var scene : current.path("scenarios")) {
            String binding = scene.path("taskScenarioId").asText();
            var old = byBinding.get(binding);
            if (old == null || !old.path("scenarioCode").equals(scene.path("scenarioCode")))
                continue;
            var overridden = current.path("parameterOverrides").path(binding);
            var fields = new java.util.LinkedHashSet<String>();
            scene.path("params").properties().forEach(e -> fields.add(e.getKey()));
            old.path("params").properties().forEach(e -> fields.add(e.getKey()));
            fields.add("hitRule");
            fields.add("overlapFraction");
            for (String field : fields) {
                boolean region = field.equals("hitRule") || field.equals("overlapFraction");
                if (overridden
                        .valueStream()
                        .anyMatch(k -> k.asText().equals(region ? "hitRule" : field))) continue;
                var before = (region ? old : old.path("params")).path(field);
                var after = (region ? scene : scene.path("params")).path(field);
                if (before.equals(after)) continue;
                String label =
                        switch (field) {
                            case "confidence" -> "置信度";
                            case "holdSeconds" -> "持续判定（秒）";
                            case "cooldownSeconds" -> "冷却（秒）";
                            case "hitRule" -> "区域命中方式";
                            case "overlapFraction" -> "最小重合占比";
                            default -> field;
                        };
                changes.add(
                        scene.path("scenarioName").asText()
                                + " · "
                                + label
                                + "："
                                + before.asText("—")
                                + " → "
                                + after.asText("—"));
            }
        }
        return List.copyOf(changes);
    }

    ObjectNode compatibleSnapshot(ObjectNode original, long task, long version) {
        var result = original.deepCopy();
        var bindings = new HashMap<String, ObjectNode>();
        for (var scene : result.withArray("scenarios")) {
            if ("standard-1".equals(scene.path("parameterRevision").asText())
                    || "standard-2".equals(scene.path("parameterRevision").asText()))
                bindings.put(scene.path("taskScenarioId").asText(), (ObjectNode) scene);
        }
        for (var row : scenarioMapper.publishedBindings(task, version)) {
            var scene = bindings.get(row.bindingId());
            if (scene == null || !row.scenarioCode().equals(scene.path("scenarioCode").asText()))
                continue;
            var params = (ObjectNode) scene.get("params");
            for (var d :
                    parameters
                            .resolve(row.scenarioCode(), row.defaultsJson())
                            .defaults()
                            .extras()) {
                if (!params.hasNonNull(d.key())
                        && d.defaultValue() != null
                        && !d.defaultValue().isNull()) {
                    params.set(d.key(), d.defaultValue());
                    scene.put("parameterRevision", "standard-2");
                }
            }
        }
        return result;
    }

    ObjectNode spec(ObjectNode config, long taskId, long version, long assignment, long epoch) {
        var spec = config.deepCopy();
        spec.remove(List.of("targetNodeId", "parameterOverrides", "parameterSelections"));
        spec.put("schemaVersion", "2.2");
        spec.put("sourceOrigin", "PLATFORM");
        spec.putNull("localSource");
        spec.put("taskId", Long.toString(taskId));
        spec.put("taskVersion", version);
        spec.put("assignmentId", Long.toString(assignment));
        spec.put("assignmentEpoch", epoch);
        spec.put("desiredState", "RUNNING");
        return spec;
    }
}
