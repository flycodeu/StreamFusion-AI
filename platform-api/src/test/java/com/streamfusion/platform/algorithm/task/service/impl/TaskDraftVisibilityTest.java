package com.streamfusion.platform.algorithm.task.service.impl;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;

import com.fasterxml.jackson.databind.node.ObjectNode;
import com.streamfusion.platform.support.CameraTestSupport;
import java.util.*;
import org.junit.jupiter.api.Test;

class TaskDraftVisibilityTest extends CameraTestSupport {
    @Test
    void taskTreeCountsDescendantsAndExcludesCamerasWithoutTasks() throws Exception {
        var auth = admin();
        String sourceId = source(auth).path("sourceId").asText();
        String first = camera(auth, sourceId, "装配相机").path("cameraId").asText();
        String other = camera(auth, sourceId, "未配置任务").path("cameraId").asText();
        String outside = camera(auth, sourceId, "外部相机").path("cameraId").asText();
        String root =
                write(post("/camera-groups"), auth, Map.of("name", "园区"), 201)
                        .path("groupId")
                        .asText();
        String branch =
                write(post("/camera-groups"), auth, Map.of("name", "车间", "parentId", root), 201)
                        .path("groupId")
                        .asText();
        placeChannelDevice(auth, first, branch);
        placeChannelDevice(auth, other, branch);
        for (int id = 41; id <= 44; id++) {
            jdbc.update(
                    """
                    INSERT INTO algo_task(id,camera_id,name,desired_state,actual_state,created_by,updated_by,updated_at)
                    VALUES(?,?,'检测任务',?,?,1,1,CURRENT_TIMESTAMP)
                    """,
                    id,
                    id == 44 ? outside : first,
                    id == 43 ? "DELETED" : "RUNNING",
                    id == 41 || id == 44 ? "RUNNING" : "STOPPED");
        }
        var groups = read("/algorithm/tasks/camera-options?kind=GROUP", auth).path("items");
        assertThat(groups).hasSize(2);
        for (var group : groups) {
            assertThat(group.path("taskCount").asLong()).isEqualTo(2);
            assertThat(group.path("runningCount").asLong()).isEqualTo(1);
        }
        var leaf =
                read("/algorithm/tasks/camera-options?kind=CAMERA&parentId=" + branch, auth)
                        .path("items");
        assertThat(leaf).hasSize(1);
        assertThat(leaf.get(0).path("id").asText()).isEqualTo(first);
        var page = read("/algorithm/tasks?groupId=" + root, auth);
        assertThat(page.path("total").asLong()).isEqualTo(2);
        assertThat(page.path("runningCount").asLong()).isEqualTo(1);
        assertThat(read("/algorithm/tasks", auth).path("runningCount").asLong()).isEqualTo(2);
    }

    @Test
    void publishedSummaryAndSearchStayFrozenAndDisabledSceneCannotBeCopied() throws Exception {
        var auth = admin();
        var channel = camera(auth, source(auth).path("sourceId").asText(), "测试通道");
        var cameraId = channel.path("cameraId").asText();
        jdbc.update(
                "UPDATE camera_device SET lifecycle='ENABLED' WHERE id=?",
                deviceOfChannel(cameraId));
        jdbc.update("UPDATE camera_channel SET lifecycle='ENABLED' WHERE id=?", cameraId);
        var profile =
                read("/preview/channels/" + cameraId, auth)
                        .at("/profiles/0/streamProfileId")
                        .asText();
        var scene =
                write(
                        post("/algorithm/scenarios"),
                        auth,
                        Map.of(
                                "name",
                                "积水",
                                "category",
                                "PPE",
                                "scenarioCode",
                                "water_pool",
                                "defaults",
                                Map.of("confidence", 0.80, "hitRule", "CENTER")),
                        201);
        var draft =
                (ObjectNode)
                        json.readTree(
                                """
            {"name":"Gate_1","cameraId":"","streamProfileId":"","runMode":"SHADOW",
             "schedule":{"mode":"CONTINUOUS","times":[],"shifts":[],"shutdowns":[]},"sampling":{"mode":"FPS","value":1},
             "inferenceResolution":{"width":1280,"height":720},
             "previewPolicy":"ON_DEMAND","evidence":{"saveAnnotatedImage":true,"saveRawImage":false,"preRecordSeconds":0,"postRecordSeconds":0},
             "defaultRegions":[],"scenarios":[{"taskScenarioId":"b1","scenarioId":"","trackFps":1,"hitRule":"CENTER","regionMode":"INHERIT","regions":[]}]}
            """);
        draft.put("cameraId", cameraId).put("streamProfileId", profile);
        ((ObjectNode) draft.at("/scenarios/0")).put("scenarioId", scene.get("id").asText());
        var receipt =
                write(
                        post("/algorithm/tasks").header("Idempotency-Key", UUID.randomUUID()),
                        auth,
                        draft,
                        201);
        String path = "/algorithm/tasks/" + receipt.path("taskId").asText();
        var published =
                write(
                        post(path + "/publish").header("Idempotency-Key", UUID.randomUUID()),
                        auth,
                        Map.of("version", receipt.get("version")),
                        200);
        var scenePath = "/algorithm/scenarios/" + scene.path("id").asText();
        var renamed =
                write(
                        put(scenePath),
                        auth,
                        Map.of("version", "0", "name", "已改场景", "category", "PPE"),
                        200);
        write(post(scenePath + "/disable"), auth, Map.of("version", renamed.get("version")), 200);
        var disabledCopy =
                write(
                        post("/algorithm/tasks").header("Idempotency-Key", UUID.randomUUID()),
                        auth,
                        draft,
                        400);
        assertThat(disabledCopy.at("/fieldErrors/0/field").asText()).isEqualTo("scenarioId");
        write(
                post("/algorithm/scenarios"),
                auth,
                Map.of("name", "重复停用编码", "category", "PPE", "scenarioCode", "water_pool"),
                409);
        var retained =
                write(
                        put(path + "/draft").header("Idempotency-Key", UUID.randomUUID()),
                        auth,
                        Map.of("draft", draft, "version", published.get("version")),
                        200);
        ((ObjectNode) draft.at("/scenarios/0")).put("taskScenarioId", "replacement");
        write(
                put(path + "/draft").header("Idempotency-Key", UUID.randomUUID()),
                auth,
                Map.of("draft", draft, "version", retained.get("version")),
                400);
        draft.put("name", "DraftOnly").put("runMode", "PRODUCTION");
        draft.putArray("scenarios");
        draft.putObject("inferenceResolution").put("width", 640).put("height", 360);
        write(
                put(path + "/draft").header("Idempotency-Key", UUID.randomUUID()),
                auth,
                Map.of("draft", draft, "version", retained.get("version")),
                200);
        var edited = read(path, auth);
        assertThat(edited.at("/draft/name").asText()).isEqualTo("DraftOnly");
        var summary = edited.get("task");
        assertThat(summary.path("name").asText()).isEqualTo("Gate_1");
        assertThat(summary.path("streamProfileId").asText()).isEqualTo(profile);
        assertThat(summary.path("runMode").asText()).isEqualTo("SHADOW");
        assertThat(summary.at("/inferenceResolution/width").asInt()).isEqualTo(1280);
        assertThat(summary.at("/scenarios/0").asText()).isEqualTo("积水");
        for (String filter :
                List.of(
                        "keyword=gate_1",
                        "scenarioName=积水",
                        "scenarioName=WATER_POOL",
                        "scenarioId=" + scene.path("id").asText(),
                        "cameraName=测试通道")) {
            var page = read("/algorithm/tasks?" + filter, auth);
            assertThat(page.path("total").asInt()).as(filter).isEqualTo(1);
            assertThat(page.at("/items/0")).isEqualTo(summary);
        }
        for (String filter : List.of("keyword=DraftOnly", "scenarioName=已改场景")) {
            assertThat(read("/algorithm/tasks?" + filter, auth).path("total").asInt())
                    .as(filter)
                    .isZero();
        }
    }
}
