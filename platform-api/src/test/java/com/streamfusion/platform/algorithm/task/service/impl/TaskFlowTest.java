package com.streamfusion.platform.algorithm.task.service.impl;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.streamfusion.platform.support.CameraTestSupport;
import java.util.*;
import org.junit.jupiter.api.Test;

@org.springframework.test.context.TestPropertySource(
        properties =
                "platform.algorithm.node-tokens.edge=test-credential-for-integration-only-0001")
class TaskFlowTest extends CameraTestSupport {
    @Test
    void modelCapacityFailureKeepsOtherScenariosEligibleUntilNodeCapacityFails() throws Exception {
        var auth = admin();
        var cameraId =
                camera(auth, source(auth).path("sourceId").asText(), "模型容量")
                        .path("cameraId")
                        .asText();
        var group = write(post("/camera-groups"), auth, Map.of("name", "园区"), 201);
        placeChannelDevice(auth, cameraId, group.path("groupId").asText());
        var profile =
                read("/preview/channels/" + cameraId, auth)
                        .at("/profiles/0/streamProfileId")
                        .asText();
        var instance = UUID.randomUUID();
        node(
                post("/nodes/register"),
                instance,
                Map.of(
                        "name",
                        "Edge",
                        "instanceId",
                        instance,
                        "scenarios",
                        Map.of("helmet", "standard-1", "fire", "standard-1", "water", "standard-1"),
                        "taskSpecVersions",
                        List.of("2.2")));
        for (String code : List.of("helmet", "fire", "water")) {
            var scene =
                    write(
                            post("/algorithm/scenarios"),
                            auth,
                            Map.of("name", code, "scenarioCode", code, "category", "PPE"),
                            201);
            var draft =
                    (ObjectNode)
                            json.readTree(
                                    """
                    {"runMode":"SHADOW","schedule":{"mode":"CONTINUOUS","times":[],"shifts":[],"shutdowns":[]},
                     "sampling":{"mode":"FPS","value":1},"previewPolicy":"ON_DEMAND",
                     "evidence":{"saveAnnotatedImage":false,"saveRawImage":false,"preRecordSeconds":0,"postRecordSeconds":0},
                     "defaultRegions":[],"scenarios":[{"taskScenarioId":"b1","trackFps":1,"regionMode":"INHERIT","regions":[]}]}
                    """);
            draft.put("cameraId", cameraId).put("streamProfileId", profile).put("name", code);
            ((ObjectNode) draft.at("/scenarios/0")).put("scenarioId", scene.path("id").asText());
            var created =
                    write(
                            post("/algorithm/tasks").header("Idempotency-Key", UUID.randomUUID()),
                            auth,
                            draft,
                            201);
            var taskId = created.get("taskId").asText();
            var published =
                    action(
                            "/algorithm/tasks/" + taskId + "/publish",
                            auth,
                            Map.of("version", created.get("version")));
            if (code.equals("water")) {
                assertThat(published.path("actualState").asText()).isEqualTo("WAITING_NODE");
                continue;
            }
            var assignments =
                    node(post("/nodes/sync"), instance, Map.of("instanceId", instance))
                            .path("assignments");
            var assignment =
                    assignments
                            .valueStream()
                            .filter(item -> item.path("taskId").asText().equals(taskId))
                            .findFirst()
                            .orElseThrow();
            var path =
                    "/assignments/"
                            + assignment.get("assignmentId").asText()
                            + "/versions/1/receipts";
            var report = new HashMap<String, Object>();
            report.put("assignmentEpoch", assignment.get("assignmentEpoch"));
            report.put("sha256", assignment.get("sha256"));
            report.put("state", "ACCEPTED");
            node(post(path), instance, report);
            report.put("state", "FAILED");
            report.put(
                    "reasonCode",
                    code.equals("helmet") ? "MODEL_CAPACITY_EXCEEDED" : "CAPACITY_EXCEEDED");
            node(post(path), instance, report);
        }
    }

    @Test
    void publishReconcileReplaceDeleteAndReadHistoricalResult() throws Exception {
        var auth = admin();
        String sourceId = source(auth).path("sourceId").asText();
        var channel = camera(auth, sourceId, "测试通道");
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
            {"name":"测试通道-积水","cameraId":"","streamProfileId":"","runMode":"SHADOW",
             "schedule":{"mode":"CONTINUOUS","times":[],"shifts":[],"shutdowns":[]},"sampling":{"mode":"FPS","value":1},
             "inferenceResolution":{"width":1280,"height":720},
             "previewPolicy":"ON_DEMAND","evidence":{"saveAnnotatedImage":false,"saveRawImage":false,"preRecordSeconds":0,"postRecordSeconds":0},
             "defaultRegions":[],"scenarios":[{"taskScenarioId":"b1","scenarioId":"","trackFps":1,"hitRule":"CENTER","regionMode":"INHERIT","regions":[]}]}
            """);
        draft.put("cameraId", cameraId).put("streamProfileId", profile);
        ((ObjectNode) draft.at("/scenarios/0")).put("scenarioId", scene.get("id").asText());
        var rootGroup =
                write(post("/camera-groups"), auth, Map.of("name", "园区"), 201)
                        .get("groupId")
                        .asText();
        var directGroup =
                write(
                                post("/camera-groups"),
                                auth,
                                Map.of("name", "车间", "parentId", rootGroup),
                                201)
                        .get("groupId")
                        .asText();
        placeChannelDevice(auth, cameraId, directGroup);
        var key = UUID.randomUUID();
        var receipt =
                write(post("/algorithm/tasks").header("Idempotency-Key", key), auth, draft, 201);
        assertThat(write(post("/algorithm/tasks").header("Idempotency-Key", key), auth, draft, 201))
                .isEqualTo(receipt);
        String path = "/algorithm/tasks/" + receipt.path("taskId").asText();
        assertDeviceScope(path, deviceOfChannel(cameraId));
        var listedItem = read("/algorithm/tasks", auth).at("/items/0");
        assertThat(listedItem.path("cameraId").asText()).isEqualTo(cameraId);
        assertThat(listedItem.at("/scenarios/0").asText()).isEqualTo("积水");
        assertThat(listedItem.path("runMode").asText()).isEqualTo("SHADOW");
        assertThat(listedItem.path("scheduleMode").asText()).isEqualTo("CONTINUOUS");
        assertThat(listedItem.at("/inferenceResolution/width").asInt()).isEqualTo(1280);
        assertThat(listedItem.at("/inferenceResolution/height").asInt()).isEqualTo(720);
        assertThat(write(post(path + "/validate"), auth, Map.of(), 200).path("issues").size())
                .isZero();
        var firstCheck = write(post(path + "/validate"), auth, Map.of(), 200);
        assertThat(firstCheck.at("/effective/runtime/evidence/saveAnnotatedImage").asBoolean())
                .isTrue();
        assertThat(firstCheck.at("/effective/scenarios/0/evidence/saveAnnotatedImage").asBoolean())
                .isTrue();
        assertThat(firstCheck.at("/effective/scenarios/0/params/confidence").asDouble())
                .isEqualTo(0.80);
        assertThat(firstCheck.at("/effective/parameterSelections/b1").toString())
                .isEqualTo("[\"confidence\",\"holdSeconds\",\"cooldownSeconds\",\"hitRule\"]");
        assertThat(firstCheck.at("/effective/scenarios/0/params/holdSeconds").asInt()).isEqualTo(2);
        var singleOverride = draft.deepCopy();
        var local = (ObjectNode) singleOverride.at("/scenarios/0");
        local.put("confidence", 0.70).putNull("hitRule");
        var otherTask =
                write(
                        post("/algorithm/tasks").header("Idempotency-Key", UUID.randomUUID()),
                        auth,
                        singleOverride,
                        201);
        String otherPath = "/algorithm/tasks/" + otherTask.path("taskId").asText();
        var resolved =
                write(post(otherPath + "/validate"), auth, Map.of(), 200)
                        .at("/effective/scenarios/0");
        var expected = ((ObjectNode) firstCheck.at("/effective/scenarios/0")).deepCopy();
        ((ObjectNode) expected.path("params")).put("confidence", 0.70);
        assertThat(resolved).isEqualTo(expected);
        local.put("holdSeconds", 45);
        write(
                put(otherPath + "/draft").header("Idempotency-Key", UUID.randomUUID()),
                auth,
                Map.of("version", otherTask.get("version"), "draft", singleOverride),
                200);
        var overrideCheck = write(post(otherPath + "/validate"), auth, Map.of(), 200);
        assertThat(overrideCheck.path("issues").size()).isZero();
        assertThat(overrideCheck.at("/effective/scenarios/0/params/holdSeconds").asInt())
                .isEqualTo(45);
        var published =
                action(
                        path + "/publish",
                        auth,
                        Map.of(
                                "version",
                                "0",
                                "configurationDigest",
                                firstCheck.get("configurationDigest")));
        var scenePath = "/algorithm/scenarios/" + scene.get("id").asText();
        var defaults =
                Map.of(
                        "confidence",
                        0.7,
                        "holdSeconds",
                        3,
                        "cooldownSeconds",
                        90,
                        "hitRule",
                        "OVERLAP",
                        "overlapFraction",
                        0.35);
        write(
                put(scenePath),
                auth,
                Map.of("name", "积水", "category", "PPE", "version", "0", "defaults", defaults),
                200);
        var nextCheck = write(post(path + "/validate"), auth, Map.of(), 200);
        assertThat(nextCheck.at("/effective/scenarios/0/params/confidence").asDouble())
                .isEqualTo(0.70);
        assertThat(nextCheck.at("/effective/scenarios/0/hitRule").asText()).isEqualTo("CENTER");
        assertThat(nextCheck.path("inheritedChanges").size()).isEqualTo(3);
        assertThat(
                        read(path + "/versions", auth)
                                .at("/0/configuration/scenarios/0/params/confidence")
                                .asDouble())
                .isEqualTo(0.80);
        write(
                post(path + "/publish").header("Idempotency-Key", UUID.randomUUID()),
                auth,
                Map.of(
                        "version",
                        published.get("version"),
                        "configurationDigest",
                        firstCheck.get("configurationDigest")),
                409);

        var custom = draft.deepCopy().put("name", "东门覆盖");
        var bound = (ObjectNode) custom.at("/scenarios/0");
        bound.put("confidence", 0.75).putNull("hitRule");
        String customPath =
                "/algorithm/tasks/"
                        + write(
                                        post("/algorithm/tasks")
                                                .header("Idempotency-Key", UUID.randomUUID()),
                                        auth,
                                        custom,
                                        201)
                                .path("taskId")
                                .asText();
        var customCheck = write(post(customPath + "/validate"), auth, Map.of(), 200);
        var effective = customCheck.at("/effective/scenarios/0");
        assertThat(effective.at("/params/confidence").asDouble()).isEqualTo(0.75);
        assertThat(effective.at("/params/cooldownSeconds").asInt()).isEqualTo(90);
        assertThat(effective.path("hitRule").asText()).isEqualTo("OVERLAP");
        assertThat(effective.path("overlapFraction").asDouble()).isEqualTo(0.35);
        assertThat(customCheck.at("/effective/parameterOverrides/b1").toString())
                .isEqualTo("[\"confidence\"]");
        bound.putNull("confidence");
        write(
                put(customPath + "/draft").header("Idempotency-Key", UUID.randomUUID()),
                auth,
                Map.of("version", "0", "draft", custom),
                200);
        assertThat(
                        write(post(customPath + "/validate"), auth, Map.of(), 200)
                                .at("/effective/scenarios/0/params/confidence")
                                .asDouble())
                .isEqualTo(0.70);
        var other = camera(auth, source(auth).path("sourceId").asText(), "其他通道");
        var moved = draft.deepCopy().put("cameraId", other.path("cameraId").asText());
        var denied =
                write(
                        put(path + "/draft").header("Idempotency-Key", UUID.randomUUID()),
                        auth,
                        Map.of("version", published.get("version"), "draft", moved),
                        400);
        assertThat(denied.at("/fieldErrors/0/field").asText()).isEqualTo("cameraId");
        assertThat(published.path("actualState").asText()).isEqualTo("WAITING_NODE");
        // A waiting version created before the width/height upgrade must use the same wire format.
        var legacy =
                (ObjectNode)
                        json.readTree(
                                jdbc.queryForObject(
                                        "SELECT config_json FROM algo_task_version WHERE task_id=? AND task_version=1",
                                        String.class,
                                        receipt.path("taskId").asText()));
        legacy.remove("inferenceResolution");
        legacy.put("inferenceMaxSide", 960);
        ((ObjectNode) legacy.path("camera"))
                .putObject("sourceResolution")
                .put("width", 1920)
                .put("height", 1080);
        jdbc.update(
                "UPDATE algo_task_version SET config_json=? WHERE task_id=? AND task_version=1",
                legacy.toString(),
                receipt.path("taskId").asText());
        var instance = UUID.randomUUID();
        var registration =
                Map.of(
                        "name",
                        "Edge",
                        "instanceId",
                        instance,
                        "scenarios",
                        Map.of("water_pool", "standard-1"),
                        "taskSpecVersions",
                        List.of("2.1", "2.2"));
        mvc.perform(
                        post("/internal/algo/v1/nodes/register")
                                .secure(true)
                                .session(auth.session())
                                .contentType("application/json")
                                .content(json.writeValueAsBytes(registration)))
                .andExpect(status().isUnauthorized());
        var wrongRevision = new HashMap<String, Object>(registration);
        wrongRevision.put("scenarios", Map.of("water_pool", "none-1"));
        node(post("/nodes/register"), instance, wrongRevision);
        assertThat(
                        node(post("/nodes/sync"), instance, Map.of("instanceId", instance))
                                .path("assignments")
                                .size())
                .isZero();
        node(post("/nodes/register"), instance, registration);
        var inventory = node(post("/nodes/sync"), instance, Map.of("instanceId", instance));
        var assigned = inventory.at("/assignments/0");
        String assignment = assigned.path("assignmentId").asText();
        String address = "/assignments/" + assignment + "/versions/1";
        var data =
                mvc.perform(machine(get(address + "/spec"), instance))
                        .andExpect(status().isOk())
                        .andReturn()
                        .getResponse();
        assertThat(
                        TaskDocuments.digest(
                                data.getContentAsString(java.nio.charset.StandardCharsets.UTF_8)))
                .isEqualTo(assigned.path("sha256").asText());
        assertThat(
                        json.readTree(data.getContentAsByteArray())
                                .at("/camera/streamProfileId")
                                .asText())
                .isEqualTo(profile);
        var wire = json.readTree(data.getContentAsByteArray());
        assertThat(wire.path("schemaVersion").asText()).isEqualTo("2.2");
        assertThat(wire.path("sourceOrigin").asText()).isEqualTo("PLATFORM");
        assertThat(wire.path("localSource").isNull()).isTrue();
        assertThat(wire.path("camera").isObject()).isTrue();
        assertThat(wire.has("parameterOverrides")).isFalse();
        assertThat(wire.has("parameterSelections")).isFalse();
        assertThat(wire.at("/scenarios/0/scenarioCode").asText()).isEqualTo("water_pool");
        assertThat(wire.at("/scenarios/0/params/confidence").asDouble()).isEqualTo(0.80);
        assertThat(wire.at("/inferenceResolution/width").asInt()).isEqualTo(960);
        assertThat(wire.at("/inferenceResolution/height").asInt()).isEqualTo(540);
        assertThat(wire.has("inferenceMaxSide")).isFalse();
        var report = new HashMap<String, Object>();
        report.put("assignmentEpoch", assigned.get("assignmentEpoch"));
        report.put("sha256", assigned.get("sha256"));
        report.put("state", "ACCEPTED");
        node(post(address + "/receipts"), instance, report);
        report.put("state", "RUNNING");
        report.put("runId", UUID.randomUUID());
        mvc.perform(
                        machine(post(address + "/receipts"), instance)
                                .contentType("application/json")
                                .content(json.writeValueAsBytes(report)))
                .andExpect(status().isBadRequest());
        var accepted =
                jdbc.queryForObject(
                                "SELECT accepted_at FROM algo_task_assignment WHERE id=? AND task_version=1",
                                java.time.LocalDateTime.class,
                                assignment)
                        .atZone(ObservationCalendar.ZONE)
                        .toInstant();
        report.put("observedAt", accepted.toString());
        node(post(address + "/receipts"), instance, report);
        var run = read(path + "/runs", auth).get(0);
        mvc.perform(
                        post(path + "/preview/" + UUID.randomUUID())
                                .session(auth.session())
                                .header(auth.header(), auth.token())
                                .contentType("application/json")
                                .content("{\"sdp\":\"v=0\"}"))
                .andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.code").value("TASK_PREVIEW_NODE_NOT_CONFIGURED"));
        var observed =
                java.time.LocalDateTime.parse(run.get("startedAt").asText())
                        .atZone(ObservationCalendar.ZONE)
                        .toInstant();
        var event =
                Map.of(
                        "eventId",
                        UUID.randomUUID(),
                        "assignmentId",
                        assignment,
                        "taskVersion",
                        1,
                        "runId",
                        report.get("runId"),
                        "bindingId",
                        "b1",
                        "observedAt",
                        observed.toString());
        // Move after the frame but before delivery. The event keeps its earlier path.
        placeChannelDevice(auth, cameraId, rootGroup);
        node(post("/events"), instance, event);
        var recorded = read("/algorithm/results", auth).at("/items/0");
        assertThat(recorded.path("groupId").asText()).isEqualTo(directGroup);
        assertThat(recorded.path("rootGroupId").asText()).isEqualTo(rootGroup);
        assertThat(
                        jdbc.queryForObject(
                                "SELECT group_path_json FROM algo_task_result", String.class))
                .isEqualTo(json.writeValueAsString(List.of(rootGroup, directGroup)));
        var v2 = action(path + "/publish", auth, Map.of("version", published.get("version")));
        var second = read(path + "/runs", auth).get(0);
        var rejection =
                Map.of(
                        "state",
                        "REJECTED",
                        "sha256",
                        second.path("sha256"),
                        "assignmentEpoch",
                        second.path("epoch"),
                        "reasonCode",
                        "UNSUPPORTED_INPUT");
        String secondAddress =
                "/assignments/" + second.path("assignmentId").asText() + "/versions/2";
        node(post(secondAddress + "/receipts"), instance, rejection);
        assertThat(read(path, auth).at("/task/appliedVersion").asText()).isEqualTo("1");
        report.remove("observedAt");
        node(post(address + "/receipts"), instance, report);
        var deletion =
                delete(path)
                        .header("If-Match", "\"" + v2.get("version").asText() + "\"")
                        .header("Idempotency-Key", UUID.randomUUID());
        var deleted = write(deletion, auth, Map.of(), 200);
        assertThat(write(deletion, auth, Map.of(), 200)).isEqualTo(deleted);
        mvc.perform(get(path).session(auth.session())).andExpect(status().isNotFound());
        node(post("/events"), instance, event);
        assertThat(read("/algorithm/results", auth).path("total").asInt()).isOne();
        report.remove("observedAt");
        report.put("state", "STOPPED");
        node(post(address + "/receipts"), instance, report);
        node(
                post(secondAddress + "/receipts"),
                instance,
                Map.of(
                        "state",
                        "STOPPED",
                        "sha256",
                        second.get("sha256"),
                        "assignmentEpoch",
                        second.get("epoch")));
        assertThat(
                        read("/algorithm/operations/" + deleted.get("operationId").asText(), auth)
                                .path("cleanupState")
                                .asText())
                .isEqualTo("STOPPED");

        write(
                put(scenePath),
                auth,
                Map.of(
                        "version",
                        "1",
                        "name",
                        "积水",
                        "category",
                        "PPE",
                        "defaults",
                        Map.of("confidence", 0.80, "cooldownSeconds", 45)),
                200);
        local.remove("holdSeconds");
        var ready =
                write(
                        put(otherPath + "/draft").header("Idempotency-Key", UUID.randomUUID()),
                        auth,
                        Map.of("version", "1", "draft", singleOverride),
                        200);
        action(otherPath + "/publish", auth, Map.of("version", ready.get("version")));
        var assignedOverride = read(otherPath + "/runs", auth).get(0).path("assignmentId").asText();
        var delivered =
                mvc.perform(
                                machine(
                                        get(
                                                "/assignments/"
                                                        + assignedOverride
                                                        + "/versions/1/spec"),
                                        instance))
                        .andExpect(status().isOk())
                        .andReturn()
                        .getResponse();
        var actualParams =
                json.readTree(delivered.getContentAsByteArray()).at("/scenarios/0/params");
        assertThat(actualParams.path("confidence").asDouble()).isEqualTo(0.70);
        assertThat(actualParams.path("cooldownSeconds").asInt()).isEqualTo(45);
        assertThat(actualParams.path("holdSeconds").asInt()).isEqualTo(2);
        assertThat(read(scenePath, auth).at("/contract/defaults/confidence").asDouble())
                .isEqualTo(0.80);

        String runningAddress = "/assignments/" + assignedOverride + "/versions/1";
        var work = read(otherPath + "/runs", auth).get(0);
        var acceptance =
                Map.of(
                        "state",
                        "ACCEPTED",
                        "sha256",
                        work.get("sha256"),
                        "assignmentEpoch",
                        work.get("epoch"));
        var acceptedOther = node(post(runningAddress + "/receipts"), instance, acceptance);
        assertThat(
                        node(post(runningAddress + "/stream"), instance, Map.of())
                                .at("/data/url")
                                .asText())
                .startsWith("rtsp://10.0.1.5:554/");
        var renewal = new HashMap<String, Object>(acceptance);
        renewal.put("state", "RUNNING");
        renewal.put("runId", UUID.randomUUID());
        renewal.put(
                "observedAt",
                java.time.Instant.parse(acceptedOther.at("/data/leaseExpiresAt").asText())
                        .minusSeconds(45)
                        .toString());
        node(post(runningAddress + "/receipts"), instance, renewal);
        renewal.remove("observedAt");
        String sourcePath = "/camera-sources/" + sourceId;
        write(
                put(sourcePath),
                auth,
                Map.of(
                        "version",
                        read(sourcePath, auth).get("version"),
                        "name",
                        "更新来源名称",
                        "remark",
                        "仅修改展示信息"),
                200);
        assertThat(
                        node(post(runningAddress + "/receipts"), instance, renewal)
                                .at("/data/state")
                                .asText())
                .isEqualTo("RUNNING");
        assertThat(
                        node(post(runningAddress + "/stream"), instance, Map.of())
                                .at("/data/url")
                                .asText())
                .startsWith("rtsp://10.0.1.5:554/");
        write(
                put(sourcePath),
                auth,
                Map.of(
                        "version",
                        read(sourcePath, auth).get("version"),
                        "endpointsUpsert",
                        List.of(
                                Map.of(
                                        "purpose",
                                        "RTSP",
                                        "scheme",
                                        "rtsp",
                                        "host",
                                        "10.0.1.6",
                                        "port",
                                        8554,
                                        "basePath",
                                        "",
                                        "tlsPolicy",
                                        "SYSTEM_CA",
                                        "authMode",
                                        "NONE"))),
                200);
        assertThat(
                        node(post(runningAddress + "/receipts"), instance, renewal)
                                .at("/data/state")
                                .asText())
                .isEqualTo("REVOKING");
        var shutdown = new HashMap<>(renewal);
        shutdown.put("state", "STOPPED");
        node(post(runningAddress + "/receipts"), instance, shutdown);
        var newAssignment =
                node(post("/nodes/sync"), instance, Map.of("instanceId", instance))
                        .at("/assignments/0");
        assertThat(newAssignment.get("assignmentId").asText()).isNotEqualTo(assignedOverride);
        String replacement =
                "/assignments/" + newAssignment.get("assignmentId").asText() + "/versions/1";
        node(
                post(replacement + "/receipts"),
                instance,
                Map.of(
                        "state",
                        "ACCEPTED",
                        "sha256",
                        newAssignment.get("sha256"),
                        "assignmentEpoch",
                        newAssignment.get("assignmentEpoch")));
        assertThat(node(post(replacement + "/stream"), instance, Map.of()).at("/data/url").asText())
                .startsWith("rtsp://10.0.1.6:8554/");
        var before = read(otherPath, auth).path("task");
        action(otherPath + "/publish", auth, Map.of("version", before.get("version")));
        assertThat(read(otherPath, auth).at("/task/publishedVersion"))
                .isEqualTo(before.get("publishedVersion"));
    }

    @Test
    void newParametersFillOldAssignmentsAndSceneDeletionKeepsVersionIdentity() throws Exception {
        var auth = admin();
        var cam = camera(auth, source(auth).path("sourceId").asText(), "新旧参数");
        String cameraId = cam.path("cameraId").asText();
        var group = write(post("/camera-groups"), auth, Map.of("name", "新组"), 201);
        placeChannelDevice(auth, cameraId, group.path("groupId").asText());
        var sceneInput = Map.of("name", "积水", "scenarioCode", "water_ext", "category", "PPE");
        var initial = new HashMap<String, Object>(sceneInput);
        initial.put(
                "defaults",
                Map.of("extras", List.of(Map.of("key", "tag", "label", "标签", "type", "TEXT"))));
        var scene = write(post("/algorithm/scenarios"), auth, initial, 201);
        String scenePath = "/algorithm/scenarios/" + scene.path("id").asText();
        var draft =
                (ObjectNode)
                        json.readTree(
                                """
                {"name":"旧版本","runMode":"SHADOW","schedule":{"mode":"CONTINUOUS","times":[],"shifts":[],"shutdowns":[]},
                 "sampling":{"mode":"FPS","value":1},"previewPolicy":"ON_DEMAND",
                 "evidence":{"saveAnnotatedImage":true,"saveRawImage":false,"preRecordSeconds":0,"postRecordSeconds":0},
                 "defaultRegions":[],"scenarios":[{"taskScenarioId":"b1","confidence":0.7,"trackFps":1,"regionMode":"INHERIT","regions":[]}]}
                """);
        draft.put("cameraId", cameraId)
                .put(
                        "streamProfileId",
                        read("/preview/channels/" + cameraId, auth)
                                .at("/profiles/0/streamProfileId")
                                .asText());
        ((ObjectNode) draft.at("/scenarios/0")).put("scenarioId", scene.path("id").asText());
        var created =
                write(
                        post("/algorithm/tasks").header("Idempotency-Key", UUID.randomUUID()),
                        auth,
                        draft,
                        201);
        String path = "/algorithm/tasks/" + created.path("taskId").asText();
        assertThat(
                        write(post(path + "/validate"), auth, Map.of(), 200)
                                .at("/effective/scenarios/0/parameterRevision")
                                .asText())
                .isEqualTo("standard-1");
        var published = action(path + "/publish", auth, Map.of("version", created.get("version")));
        var extras =
                List.of(
                        Map.of(
                                "key",
                                "minArea",
                                "label",
                                "最小面积",
                                "type",
                                "NUMBER",
                                "defaultValue",
                                0),
                        Map.of(
                                "key",
                                "reflect",
                                "label",
                                "反光过滤",
                                "type",
                                "BOOLEAN",
                                "defaultValue",
                                false),
                        Map.of("key", "tag", "label", "标签", "type", "TEXT"));
        write(
                put(scenePath),
                auth,
                Map.of(
                        "name",
                        "积水",
                        "category",
                        "PPE",
                        "version",
                        "0",
                        "defaults",
                        Map.of("extras", extras)),
                200);
        var adjusted =
                List.of(
                        Map.of(
                                "key",
                                "minArea",
                                "label",
                                "最小面积",
                                "type",
                                "NUMBER",
                                "defaultValue",
                                12),
                        Map.of(
                                "key",
                                "reflect",
                                "label",
                                "反光过滤",
                                "type",
                                "BOOLEAN",
                                "defaultValue",
                                false),
                        Map.of("key", "tag", "label", "标签", "type", "TEXT"));
        write(
                put(scenePath),
                auth,
                Map.of(
                        "name",
                        "积水",
                        "category",
                        "PPE",
                        "version",
                        "1",
                        "defaults",
                        Map.of("extras", adjusted)),
                200);
        var usage = read(scenePath + "/usage", auth);
        assertThat(usage.at("/tasks/items/0/id").asText())
                .isEqualTo(created.path("taskId").asText());
        write(delete(scenePath).header("If-Match", "\"2\""), auth, null, 409);
        write(post(scenePath + "/disable"), auth, Map.of("version", "2"), 200);
        var instance = UUID.randomUUID();
        var registration =
                Map.of(
                        "name",
                        "Edge",
                        "instanceId",
                        instance,
                        "scenarios",
                        Map.of("water_ext", "standard-2", "removed_scene", "standard-1"),
                        "taskSpecVersions",
                        List.of("2.1", "2.2"));
        node(post("/nodes/register"), instance, registration);
        assertThat(
                        node(post("/nodes/sync"), instance, Map.of("instanceId", instance))
                                .path("assignments"))
                .isEmpty();
        write(post(scenePath + "/enable"), auth, Map.of("version", "3"), 200);
        var assignment =
                node(post("/nodes/sync"), instance, Map.of("instanceId", instance))
                        .at("/assignments/0/assignmentId")
                        .asText();
        var wire =
                mvc.perform(
                                machine(
                                        get("/assignments/" + assignment + "/versions/1/spec"),
                                        instance))
                        .andExpect(status().isOk())
                        .andReturn()
                        .getResponse();
        var bound = json.readTree(wire.getContentAsByteArray()).at("/scenarios/0");
        assertThat(bound.path("parameterRevision").asText()).isEqualTo("standard-2");
        var params = bound.path("params");
        assertThat(params.path("confidence").asDouble()).isEqualTo(0.7);
        assertThat(params.get("minArea").intValue()).isEqualTo(12);
        assertThat(params.get("reflect").booleanValue()).isFalse();
        assertThat(params.has("tag")).isFalse();
        assertThat(
                        read(path + "/versions", auth)
                                .at("/0/configuration/scenarios/0/params")
                                .has("minArea"))
                .isFalse();
        write(
                delete(path)
                        .header("If-Match", "\"" + published.get("version").asText() + "\"")
                        .header("Idempotency-Key", UUID.randomUUID()),
                auth,
                null,
                200);
        assertThat(read(scenePath + "/usage", auth).get("occupied").asBoolean()).isFalse();
        write(delete(scenePath).header("If-Match", "\"4\""), auth, null, 200);
        var replacement = write(post("/algorithm/scenarios"), auth, sceneInput, 201);
        assertThat(replacement.get("id")).isNotEqualTo(scene.get("id"));
    }

    private org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder machine(
            org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder request,
            UUID instance) {
        return request.with(
                        r -> {
                            r.setRequestURI("/internal/algo/v1" + r.getRequestURI());
                            return r;
                        })
                .secure(true)
                .header("X-Node-Id", "edge")
                .header("Authorization", "Bearer test-credential-for-integration-only-0001")
                .header("X-Agent-Instance", instance);
    }

    private JsonNode node(
            org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder request,
            UUID instance,
            Object body)
            throws Exception {
        var response =
                mvc.perform(
                                machine(request, instance)
                                        .contentType("application/json")
                                        .content(json.writeValueAsBytes(body)))
                        .andExpect(status().isOk())
                        .andReturn()
                        .getResponse();
        return json.readTree(response.getContentAsByteArray());
    }

    private void assertDeviceScope(String path, String deviceId) throws Exception {
        jdbc.update(
                "INSERT INTO sys_user(id,username,password,status,must_change_password) SELECT 901,'ScopeReader',password,1,FALSE FROM sys_user WHERE username='CameraAdmin'");
        jdbc.update(
                "INSERT INTO sys_role(id,code,name,status) VALUES(902,'TASK_OPERATOR','任务操作','ENABLED')");
        jdbc.update("INSERT INTO sys_user_role(user_id,role_id) VALUES(901,902)");
        jdbc.update("INSERT INTO sys_role_menu(role_id,menu_id) VALUES(902,1202)");
        var auth = login("ScopeReader", "AdminPass1!");
        mvc.perform(get("/algorithm/tasks").session(auth.session()))
                .andExpect(status().isForbidden());
        jdbc.update("INSERT INTO sys_role_menu(role_id,menu_id) VALUES(902,1101)");
        assertThat(read("/algorithm/tasks", auth).path("total").asInt()).isZero();
        mvc.perform(get(path).session(auth.session())).andExpect(status().isNotFound());
        jdbc.update("INSERT INTO camera_user_scope(user_id) VALUES(901)");
        jdbc.update(
                "INSERT INTO camera_user_device_grant(user_id,device_id,created_at,created_by) VALUES(901,?,CURRENT_TIMESTAMP,901)",
                deviceId);
        assertThat(read("/algorithm/tasks", auth).path("total").asInt()).isOne();
        jdbc.update("DELETE FROM camera_user_device_grant WHERE user_id=901");
        mvc.perform(get(path).session(auth.session())).andExpect(status().isNotFound());
    }

    private JsonNode action(String path, Csrf auth, Object body) throws Exception {
        return write(post(path).header("Idempotency-Key", UUID.randomUUID()), auth, body, 200);
    }
}
