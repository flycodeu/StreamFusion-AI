package com.streamfusion.platform.nodes;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.streamfusion.platform.algorithm.task.mapper.AlgorithmNodeMapper;
import com.streamfusion.platform.support.CameraTestSupport;
import com.sun.net.httpserver.HttpServer;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.LocalDateTime;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.context.TestPropertySource;

@TestPropertySource(
        properties =
                "platform.algorithm.node-tokens.edge=test-credential-for-integration-only-0001")
class NodeManagementIntegrationTest extends CameraTestSupport {
    @Autowired AlgorithmNodeMapper nodes;
    private final String registry = "/nodes/registry";

    private int machineHttp(String nodeId, String token, String path, UUID instance, Object body)
            throws Exception {
        return mvc.perform(
                        post("/internal/algo/v1/nodes/" + path)
                                .secure(false)
                                .header("X-Node-Id", nodeId)
                                .header("Authorization", "Bearer " + token)
                                .header("X-Agent-Instance", instance)
                                .contentType("application/json")
                                .content(json.writeValueAsBytes(body)))
                .andReturn()
                .getResponse()
                .getStatus();
    }

    private JsonNode currentReport(String node, String token, UUID instance, int status)
            throws Exception {
        var response =
                mvc.perform(
                                org.springframework.test.web.servlet.request.MockMvcRequestBuilders
                                        .get("/internal/algo/v1/nodes/capabilities")
                                        .header("X-Node-Id", node)
                                        .header("Authorization", "Bearer " + token)
                                        .header("X-Agent-Instance", instance))
                        .andReturn()
                        .getResponse();
        assertThat(response.getStatus()).isEqualTo(status);
        return json.readTree(response.getContentAsByteArray()).path("data");
    }

    @Test
    void nodeProvisioningHttpRegistrationProbeTokenRotationAndDeletion() throws Exception {
        var auth = admin();
        String dynamicNodeId = "dyn-node-01";
        var instance = UUID.randomUUID();
        var registration =
                Map.of(
                        "instanceId",
                        instance,
                        "taskSpecVersions",
                        List.of("2.1", "2.2"),
                        "scenarios",
                        Map.of("helmet_missing", "standard-1"),
                        "name",
                        "Agent identity");

        // Unregistered node cannot authenticate.
        assertThat(
                        machineHttp(
                                dynamicNodeId,
                                "invalid-token-" + "x".repeat(32),
                                "register",
                                instance,
                                registration))
                .isEqualTo(401);

        // Create node profile and obtain one-time access token.
        var profile =
                new HashMap<String, Object>(
                        Map.of(
                                "nodeId",
                                dynamicNodeId,
                                "name",
                                "东门边缘节点",
                                "protocol",
                                "http",
                                "host",
                                "127.0.0.1",
                                "port",
                                8100,
                                "remark",
                                "联调测试节点"));
        var createRes =
                mvc.perform(
                                post(registry)
                                        .session(auth.session())
                                        .header(auth.header(), auth.token())
                                        .contentType("application/json")
                                        .content(json.writeValueAsBytes(profile)))
                        .andExpect(status().isCreated())
                        .andExpect(header().string("Cache-Control", "no-store"))
                        .andReturn();
        JsonNode createdData =
                json.readTree(createRes.getResponse().getContentAsByteArray()).path("data");
        String accessToken = createdData.path("accessToken").asText();
        assertThat(accessToken).startsWith("sf_node_");
        assertThat(createdData.at("/node/connectionState").asText()).isEqualTo("PENDING");
        assertThat(createdData.at("/node/tokenConfigured").asBoolean()).isTrue();
        assertThat(createdData.at("/node/protocol").asText()).isEqualTo("http");

        // Duplicate create returns 409.
        write(post(registry), auth, profile, 409);

        // Dynamic token works over plain HTTP.
        assertThat(machineHttp(dynamicNodeId, accessToken, "register", instance, registration))
                .isEqualTo(200);
        JsonNode row = read(registry + "?keyword=东门&state=ONLINE", auth).at("/items/0");
        assertThat(row.path("name").asText()).isEqualTo("东门边缘节点");
        assertThat(row.path("reportedName").asText()).isEqualTo("Agent identity");
        assertThat(row.path("connectionState").asText()).isEqualTo("ONLINE");
        assertThat(row.path("capability").isNull()).isTrue();
        assertThat(read(registry + "?state=PENDING", auth).path("total").asInt()).isZero();

        // Candidate selection includes DB-authenticated nodes.
        var cutoff = LocalDateTime.of(2000, 1, 1, 0, 0);
        assertThat(nodes.candidateRows(cutoff, null, null))
                .extracting(AlgorithmNodeMapper.CandidateRow::nodeId)
                .contains(dynamicNodeId);

        // Report capabilities without any simulation fields.
        var report =
                (com.fasterxml.jackson.databind.node.ObjectNode)
                        json.readTree(
                                java.nio.file.Files.readString(
                                        java.nio.file.Path.of(
                                                "../contracts/examples/node-capability.example.json")));
        assertThat(
                        currentReport(dynamicNodeId, accessToken, instance, 200)
                                .path("reportStatus")
                                .asText())
                .isEqualTo("PENDING");
        currentReport(dynamicNodeId, accessToken, UUID.randomUUID(), 409);
        var firstInvalid = report.deepCopy().put("sequence", 1).put("runningTasks", -1);
        assertThat(machineHttp(dynamicNodeId, accessToken, "capabilities", instance, firstInvalid))
                .isEqualTo(400);
        var rejectedFirst = currentReport(dynamicNodeId, accessToken, instance, 200);
        assertThat(rejectedFirst.path("reportStatus").asText()).isEqualTo("REJECTED");
        assertThat(rejectedFirst.path("reportedAt").isNull()).isTrue();
        assertThat(rejectedFirst.path("capability").isNull()).isTrue();
        assertThat(
                        machineHttp(
                                dynamicNodeId,
                                accessToken,
                                "capabilities",
                                UUID.randomUUID(),
                                report))
                .isEqualTo(409);
        assertThat(machineHttp(dynamicNodeId, accessToken, "capabilities", instance, report))
                .isEqualTo(200);
        assertThat(
                        read(registry + "/" + dynamicNodeId, auth)
                                .at("/capability/models/0/code")
                                .asText())
                .isEqualTo("helmet_detector");
        var invalid = report.deepCopy().put("runtimeState", "UNAVAILABLE");
        assertThat(machineHttp(dynamicNodeId, accessToken, "capabilities", instance, invalid))
                .isEqualTo(400);
        var afterRejection = currentReport(dynamicNodeId, accessToken, instance, 200);
        var adminView = read(registry + "/" + dynamicNodeId, auth);
        for (String field :
                List.of(
                        "reportStatus",
                        "connectionState",
                        "scenarios",
                        "capability",
                        "reportedAt",
                        "assignmentCounts")) {
            assertThat(afterRejection.path(field)).as(field).isEqualTo(adminView.path(field));
        }
        assertThat(afterRejection.path("reportStatus").asText()).isEqualTo("REJECTED");
        assertThat(afterRejection.at("/capability/models/0/code").asText())
                .isEqualTo("helmet_detector");
        var replay = report.deepCopy().put("runningTasks", 99);
        assertThat(machineHttp(dynamicNodeId, accessToken, "capabilities", instance, replay))
                .isEqualTo(200);
        var replayed = currentReport(dynamicNodeId, accessToken, instance, 200);
        assertThat(replayed.path("capability")).isEqualTo(afterRejection.path("capability"));
        assertThat(replayed.path("reportedAt")).isEqualTo(afterRejection.path("reportedAt"));
        assertThat(replayed.path("reportStatus").asText()).isEqualTo("CURRENT");
        report.put("sequence", 2).putArray("models");
        assertThat(machineHttp(dynamicNodeId, accessToken, "capabilities", instance, report))
                .isEqualTo(200);
        report.put("sequence", 1).put("runningTasks", 4);
        assertThat(machineHttp(dynamicNodeId, accessToken, "capabilities", instance, report))
                .isEqualTo(200);
        var latest = read(registry + "/" + dynamicNodeId, auth);
        assertThat(latest.path("reportStatus").asText()).isEqualTo("CURRENT");
        assertThat(latest.at("/capability/runningTasks").asInt()).isZero();
        assertThat(latest.at("/capability/models").isEmpty()).isTrue();

        // Rotate token: old token immediately rejected, new token accepted.
        var rotateRes =
                write(post(registry + "/" + dynamicNodeId + "/token/rotate"), auth, null, 200);
        String rotatedToken = rotateRes.path("accessToken").asText();
        assertThat(rotatedToken).isNotEqualTo(accessToken);
        assertThat(machineHttp(dynamicNodeId, accessToken, "capabilities", instance, report))
                .isEqualTo(401);
        report.put("sequence", 3);
        assertThat(machineHttp(dynamicNodeId, rotatedToken, "capabilities", instance, report))
                .isEqualTo(200);

        // Probe health against local stub server.
        HttpServer stub = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        stub.createContext(
                "/health",
                exchange -> {
                    byte[] payload =
                            "{\"status\":\"UP\",\"service\":\"node-agent\",\"mode\":\"platform-sync\"}"
                                    .getBytes(StandardCharsets.UTF_8);
                    exchange.getResponseHeaders().add("Content-Type", "application/json");
                    exchange.sendResponseHeaders(200, payload.length);
                    exchange.getResponseBody().write(payload);
                    exchange.close();
                });
        stub.start();
        int stubPort = stub.getAddress().getPort();
        try {
            var preProbe =
                    write(
                            post(registry + "/probe"),
                            auth,
                            Map.of("protocol", "http", "host", "127.0.0.1", "port", stubPort),
                            200);
            assertThat(preProbe.path("reachable").asBoolean()).isTrue();
            assertThat(preProbe.path("service").asText()).isEqualTo("node-agent");

            profile.put("name", "新名称");
            profile.put("port", stubPort);
            profile.put("version", rotateRes.at("/node/version").asText());
            write(put(registry + "/" + dynamicNodeId), auth, profile, 200);
            write(put(registry + "/" + dynamicNodeId), auth, profile, 409);
            write(
                    put(registry + "/missing-node"),
                    auth,
                    Map.of(
                            "nodeId", "missing-node",
                            "name", "不存在",
                            "protocol", "http",
                            "host", "127.0.0.1",
                            "port", 8100,
                            "version", "1"),
                    404);

            var probed = write(post(registry + "/" + dynamicNodeId + "/probe"), auth, null, 200);
            assertThat(probed.at("/probe/reachable").asBoolean()).isTrue();
            assertThat(probed.at("/node/lastProbeOk").asBoolean()).isTrue();
        } finally {
            stub.stop(0);
        }

        // Updating address clears previous probe snapshot.
        profile.put("port", 65432);
        profile.put("version", read(registry + "/" + dynamicNodeId, auth).path("version").asText());
        var updatedNode = write(put(registry + "/" + dynamicNodeId), auth, profile, 200);
        assertThat(updatedNode.path("lastProbeOk").isNull()).isTrue();

        // Failed probe records reachable=false without 500.
        var failedProbe = write(post(registry + "/" + dynamicNodeId + "/probe"), auth, null, 200);
        assertThat(failedProbe.at("/probe/reachable").asBoolean()).isFalse();
        assertThat(failedProbe.at("/node/lastProbeOk").asBoolean()).isFalse();

        // Legacy static token fallback continues to work over HTTP.
        var staticInstance = UUID.randomUUID();
        assertThat(
                        machineHttp(
                                "edge",
                                "test-credential-for-integration-only-0001",
                                "register",
                                staticInstance,
                                Map.of(
                                        "instanceId",
                                        staticInstance,
                                        "taskSpecVersions",
                                        List.of("2.1", "2.2"),
                                        "scenarios",
                                        Map.of("helmet_missing", "standard-1"),
                                        "name",
                                        "Static Edge")))
                .isEqualTo(200);

        // OFFLINE state filter works after heartbeat ages out.
        jdbc.update(
                "UPDATE algo_node SET last_heartbeat_at='2000-01-01 00:00:00' WHERE node_id=?",
                dynamicNodeId);
        assertThat(read(registry + "/" + dynamicNodeId, auth).path("connectionState").asText())
                .isEqualTo("OFFLINE");
        assertThat(read(registry + "?state=OFFLINE", auth).path("total").asInt()).isEqualTo(1);

        // Delete removes node, capability, and profile.
        write(delete(registry + "/" + dynamicNodeId), auth, null, 200);
        mvc.perform(get(registry + "/" + dynamicNodeId).session(auth.session()))
                .andExpect(status().isNotFound());

        // Menu uses the 4-character title "算法节点".
        assertThat(
                        jdbc.queryForObject(
                                "SELECT name FROM sys_menu WHERE module_key='node_registry'",
                                String.class))
                .isEqualTo("算法节点");
        assertThat(
                        jdbc.queryForObject(
                                "SELECT parent_id FROM sys_menu WHERE module_key='node_registry'",
                                Long.class))
                .isEqualTo(1600L);
        mvc.perform(get(registry)).andExpect(status().isUnauthorized());
    }

    @Test
    void dbProvisionedNodePublishesCountsRunningAndClearsStoppedTasks() throws Exception {
        var auth = admin();
        String dbNode = "db-edge-01";
        var instance = UUID.randomUUID();
        var created =
                write(
                        post(registry),
                        auth,
                        Map.of(
                                "nodeId", dbNode,
                                "name", "数据库登记节点",
                                "protocol", "http",
                                "host", "127.0.0.1",
                                "port", 8100),
                        201);
        String token = created.path("accessToken").asText();
        assertThat(
                        machineHttp(
                                dbNode,
                                token,
                                "register",
                                instance,
                                Map.of(
                                        "instanceId",
                                        instance,
                                        "taskSpecVersions",
                                        List.of("2.1", "2.2"),
                                        "scenarios",
                                        Map.of("water_pool", "standard-1"),
                                        "name",
                                        "DB Edge")))
                .isEqualTo(200);

        var channel = camera(auth, source(auth).path("sourceId").asText(), "联调通道");
        String cameraId = channel.path("cameraId").asText();
        jdbc.update(
                "UPDATE camera_device SET lifecycle='ENABLED' WHERE id=?",
                deviceOfChannel(cameraId));
        jdbc.update("UPDATE camera_channel SET lifecycle='ENABLED' WHERE id=?", cameraId);
        String streamProfileId =
                read("/preview/channels/" + cameraId, auth)
                        .at("/profiles/0/streamProfileId")
                        .asText();
        var scene =
                write(
                        post("/algorithm/scenarios"),
                        auth,
                        Map.of(
                                "name",
                                "积水监测",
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
            {"name":"节点联调任务","cameraId":"","streamProfileId":"","targetNodeId":"","runMode":"SHADOW",
             "schedule":{"mode":"CONTINUOUS","times":[],"shifts":[],"shutdowns":[]},"sampling":{"mode":"FPS","value":1},
             "inferenceResolution":{"width":1280,"height":720},
             "previewPolicy":"ON_DEMAND","evidence":{"saveAnnotatedImage":true,"saveRawImage":false,"preRecordSeconds":0,"postRecordSeconds":0},
             "defaultRegions":[],"scenarios":[{"taskScenarioId":"b1","scenarioId":"","trackFps":1,"hitRule":"CENTER","regionMode":"INHERIT","regions":[]}]}
            """);
        draft.put("cameraId", cameraId)
                .put("streamProfileId", streamProfileId)
                .put("targetNodeId", dbNode);
        ((ObjectNode) draft.at("/scenarios/0")).put("scenarioId", scene.get("id").asText());

        var createdTask =
                write(
                        post("/algorithm/tasks")
                                .header("Idempotency-Key", UUID.randomUUID().toString()),
                        auth,
                        draft,
                        201);
        String taskId = createdTask.path("taskId").asText();

        var validation = write(post("/algorithm/tasks/" + taskId + "/validate"), auth, null, 200);
        assertThat(validation.path("issues").isEmpty()).isTrue();

        var published =
                write(
                        post("/algorithm/tasks/" + taskId + "/publish")
                                .header("Idempotency-Key", UUID.randomUUID().toString()),
                        auth,
                        Map.of(
                                "version",
                                createdTask.path("version").asText(),
                                "configurationDigest",
                                validation.path("configurationDigest").asText()),
                        200);
        assertThat(published.path("desiredState").asText()).isEqualTo("RUNNING");

        var syncRes =
                mvc.perform(
                                post("/internal/algo/v1/nodes/sync")
                                        .secure(false)
                                        .header("X-Node-Id", dbNode)
                                        .header("Authorization", "Bearer " + token)
                                        .header("X-Agent-Instance", instance)
                                        .contentType("application/json")
                                        .content(
                                                json.writeValueAsBytes(
                                                        Map.of(
                                                                "instanceId",
                                                                instance,
                                                                "afterId",
                                                                0,
                                                                "afterVersion",
                                                                0))))
                        .andExpect(status().isOk())
                        .andReturn()
                        .getResponse();
        JsonNode assignment = json.readTree(syncRes.getContentAsByteArray()).at("/assignments/0");
        String assignmentId = assignment.path("assignmentId").asText();
        long taskVersion = assignment.path("taskVersion").asLong();
        long epoch = assignment.path("assignmentEpoch").asLong();
        String sha256 = assignment.path("sha256").asText();
        String receiptsPath =
                "/internal/algo/v1/assignments/"
                        + assignmentId
                        + "/versions/"
                        + taskVersion
                        + "/receipts";

        mvc.perform(
                        post(receiptsPath)
                                .secure(false)
                                .header("X-Node-Id", dbNode)
                                .header("Authorization", "Bearer " + token)
                                .header("X-Agent-Instance", instance)
                                .contentType("application/json")
                                .content(
                                        json.writeValueAsBytes(
                                                Map.of(
                                                        "state",
                                                        "ACCEPTED",
                                                        "assignmentEpoch",
                                                        epoch,
                                                        "sha256",
                                                        sha256))))
                .andExpect(status().isOk());
        assertThat(read(registry + "/" + dbNode, auth).path("acceptedAssignments").asInt())
                .isEqualTo(1);

        String runId = UUID.randomUUID().toString();
        mvc.perform(
                        post(receiptsPath)
                                .secure(false)
                                .header("X-Node-Id", dbNode)
                                .header("Authorization", "Bearer " + token)
                                .header("X-Agent-Instance", instance)
                                .contentType("application/json")
                                .content(
                                        json.writeValueAsBytes(
                                                Map.of(
                                                        "state",
                                                        "RUNNING",
                                                        "assignmentEpoch",
                                                        epoch,
                                                        "sha256",
                                                        sha256,
                                                        "runId",
                                                        runId,
                                                        "observedAt",
                                                        Instant.now().toString()))))
                .andExpect(status().isOk());
        // RUNNING task remains counted in node acceptedAssignments.
        assertThat(read(registry + "/" + dbNode, auth).path("acceptedAssignments").asInt())
                .isEqualTo(1);
        assertThat(read("/algorithm/tasks?nodeId=" + dbNode, auth).path("total").asInt())
                .isEqualTo(1);

        // Stop and confirm stopped clears active assignment from node task list.
        write(
                post("/algorithm/tasks/" + taskId + "/stop")
                        .header("Idempotency-Key", UUID.randomUUID().toString()),
                auth,
                Map.of("version", published.path("version").asText()),
                200);
        mvc.perform(
                        post(receiptsPath)
                                .secure(false)
                                .header("X-Node-Id", dbNode)
                                .header("Authorization", "Bearer " + token)
                                .header("X-Agent-Instance", instance)
                                .contentType("application/json")
                                .content(
                                        json.writeValueAsBytes(
                                                Map.of(
                                                        "state",
                                                        "STOPPED",
                                                        "assignmentEpoch",
                                                        epoch,
                                                        "sha256",
                                                        sha256,
                                                        "runId",
                                                        runId))))
                .andExpect(status().isOk());
        assertThat(read("/algorithm/tasks?nodeId=" + dbNode, auth).path("total").asInt())
                .isEqualTo(0);
        assertThat(read(registry + "/" + dbNode, auth).path("acceptedAssignments").asInt())
                .isEqualTo(0);

        // @Valid on TaskQueryDto rejects invalid nodeId query parameter.
        mvc.perform(get("/algorithm/tasks").param("nodeId", "../bad").session(auth.session()))
                .andExpect(status().isBadRequest());

        // Mismatched case X-Node-Id is rejected even with valid token.
        assertThat(
                        machineHttp(
                                "DB-EDGE-01",
                                token,
                                "register",
                                instance,
                                Map.of(
                                        "instanceId",
                                        instance,
                                        "taskSpecVersions",
                                        List.of("2.1", "2.2"),
                                        "scenarios",
                                        Map.of("water_pool", "standard-1"),
                                        "name",
                                        "Wrong Case")))
                .isEqualTo(401);

        // Publishing with a disabled scenario returns 400 VALIDATION_ERROR (not 500 on
        // scenarios[0]).
        jdbc.update("UPDATE algo_scenario SET enabled=FALSE WHERE id=?", scene.get("id").asLong());
        var latestTask = read("/algorithm/tasks/" + taskId, auth);
        write(
                post("/algorithm/tasks/" + taskId + "/publish")
                        .header("Idempotency-Key", UUID.randomUUID().toString()),
                auth,
                Map.of("version", latestTask.at("/task/version").asText()),
                400);
    }

    @Test
    void resourceTelemetryDrainingSoftCapAndCapacityRejectionReconcileAcrossNodes()
            throws Exception {
        var auth = admin();
        var instBusy = UUID.randomUUID();
        var instIdle = UUID.randomUUID();
        String busyNode = "gpu-busy-01";
        String idleNode = "gpu-idle-02";

        String busyToken =
                write(
                                post(registry),
                                auth,
                                Map.of(
                                        "nodeId",
                                        busyNode,
                                        "name",
                                        "高负载节点",
                                        "protocol",
                                        "http",
                                        "host",
                                        "127.0.0.1",
                                        "port",
                                        8101,
                                        "maxTasks",
                                        8,
                                        "schedulable",
                                        "ACTIVE",
                                        "allowCredentialedStream",
                                        true),
                                201)
                        .path("accessToken")
                        .asText();
        String idleToken =
                write(
                                post(registry),
                                auth,
                                Map.of(
                                        "nodeId",
                                        idleNode,
                                        "name",
                                        "空闲节点",
                                        "protocol",
                                        "http",
                                        "host",
                                        "127.0.0.1",
                                        "port",
                                        8102,
                                        "maxTasks",
                                        16,
                                        "schedulable",
                                        "ACTIVE",
                                        "allowCredentialedStream",
                                        false),
                                201)
                        .path("accessToken")
                        .asText();

        for (var entry :
                List.of(
                        Map.entry(busyNode, Map.entry(busyToken, instBusy)),
                        Map.entry(idleNode, Map.entry(idleToken, instIdle)))) {
            assertThat(
                            machineHttp(
                                    entry.getKey(),
                                    entry.getValue().getKey(),
                                    "register",
                                    entry.getValue().getValue(),
                                    Map.of(
                                            "instanceId",
                                            entry.getValue().getValue(),
                                            "taskSpecVersions",
                                            List.of("2.1", "2.2"),
                                            "scenarios",
                                            Map.of("helmet_missing", "standard-1"),
                                            "name",
                                            entry.getKey())))
                    .isEqualTo(200);
        }

        // Report high load on busyNode and low load on idleNode.
        assertThat(
                        machineHttp(
                                busyNode,
                                busyToken,
                                "capabilities",
                                instBusy,
                                Map.of(
                                        "sequence",
                                        1,
                                        "sampledAt",
                                        "2026-12-06T09:00:00Z",
                                        "runtimeState",
                                        "ONLINE",
                                        "runtimeMode",
                                        "worker",
                                        "admissionStatus",
                                        "DEGRADED",
                                        "maxTasks",
                                        8,
                                        "models",
                                        List.of(
                                                Map.of(
                                                        "code",
                                                        "helmet_detector",
                                                        "name",
                                                        "安全帽检测",
                                                        "scenarios",
                                                        List.of("helmet_missing"))),
                                        "runningTasks",
                                        6,
                                        "resources",
                                        Map.ofEntries(
                                                Map.entry("cpuPercent", 85.0),
                                                Map.entry("cpuCores", 16),
                                                Map.entry("memoryUsedMiB", 26000),
                                                Map.entry("memoryTotalMiB", 32768),
                                                Map.entry("memoryPercent", 82.0),
                                                Map.entry("gpuCount", 1),
                                                Map.entry("gpuName", "RTX 4090"),
                                                Map.entry("gpuPercent", 88.0),
                                                Map.entry("vramUsedMiB", 20000),
                                                Map.entry("vramTotalMiB", 24576),
                                                Map.entry("vramPercent", 81.4)))))
                .isEqualTo(200);
        assertThat(
                        machineHttp(
                                idleNode,
                                idleToken,
                                "capabilities",
                                instIdle,
                                Map.of(
                                        "sequence",
                                        1,
                                        "sampledAt",
                                        "2026-12-06T09:00:00Z",
                                        "runtimeState",
                                        "ONLINE",
                                        "runtimeMode",
                                        "worker",
                                        "admissionStatus",
                                        "AVAILABLE",
                                        "maxTasks",
                                        16,
                                        "models",
                                        List.of(
                                                Map.of(
                                                        "code",
                                                        "helmet_detector",
                                                        "name",
                                                        "安全帽检测",
                                                        "scenarios",
                                                        List.of("helmet_missing"))),
                                        "runningTasks",
                                        1,
                                        "scenarioTracking",
                                        Map.of("helmet_missing", true, "new_plugin", false),
                                        "resources",
                                        Map.ofEntries(
                                                Map.entry("cpuPercent", 15.0),
                                                Map.entry("cpuCores", 16),
                                                Map.entry("memoryUsedMiB", 4096),
                                                Map.entry("memoryTotalMiB", 32768),
                                                Map.entry("memoryPercent", 12.5),
                                                Map.entry("gpuCount", 1),
                                                Map.entry("gpuName", "RTX 4090"),
                                                Map.entry("gpuPercent", 18.0),
                                                Map.entry("vramUsedMiB", 3072),
                                                Map.entry("vramTotalMiB", 24576),
                                                Map.entry("vramPercent", 12.5)))))
                .isEqualTo(200);

        var idleDetail = read(registry + "/" + idleNode, auth);
        assertThat(idleDetail.path("maxTasks").asInt()).isEqualTo(16);
        assertThat(idleDetail.path("schedulable").asText()).isEqualTo("ACTIVE");
        assertThat(idleDetail.path("allowCredentialedStream").asBoolean()).isFalse();
        assertThat(idleDetail.at("/capability/resources/gpuName").asText()).isEqualTo("RTX 4090");
        assertThat(idleDetail.at("/capability/admissionStatus").asText()).isEqualTo("AVAILABLE");

        // Task node options include dynamic load summary.
        var options = read("/algorithm/tasks/node-options", auth);
        assertThat(options.isArray()).isTrue();
        boolean sawIdleTelemetry = false;
        for (var opt : options) {
            if (idleNode.equals(opt.path("id").asText())) {
                assertThat(opt.path("maxTasks").asInt()).isEqualTo(16);
                assertThat(opt.path("runningTasks").asInt()).isEqualTo(1);
                assertThat(opt.path("gpuPercent").asDouble()).isEqualTo(18.0);
                assertThat(opt.at("/scenarioTracking/helmet_missing").booleanValue()).isTrue();
                assertThat(opt.at("/scenarioTracking/new_plugin").asText()).isEqualTo("false");
                sawIdleTelemetry = true;
            } else if (busyNode.equals(opt.path("id").asText())) {
                assertThat(opt.hasNonNull("scenarioTracking")).isFalse();
            }
        }
        assertThat(sawIdleTelemetry).isTrue();
        jdbc.update(
                "UPDATE algo_node_capability SET received_at=DATEADD('MINUTE',-2,received_at) WHERE node_id=?",
                idleNode);
        for (var opt : read("/algorithm/tasks/node-options", auth))
            if (idleNode.equals(opt.path("id").asText()))
                assertThat(opt.hasNonNull("scenarioTracking")).isFalse();
        jdbc.update(
                "UPDATE algo_node_capability SET received_at=DATEADD('MINUTE',2,received_at) WHERE node_id=?",
                idleNode);

        // Auto-dispatch selects the idle node with more headroom over the busy node.
        var channel = camera(auth, source(auth).path("sourceId").asText(), "调度测试通道");
        String cameraId = channel.path("cameraId").asText();
        jdbc.update(
                "UPDATE camera_device SET lifecycle='ENABLED' WHERE id=?",
                deviceOfChannel(cameraId));
        jdbc.update("UPDATE camera_channel SET lifecycle='ENABLED' WHERE id=?", cameraId);
        String streamProfileId =
                read("/preview/channels/" + cameraId, auth)
                        .at("/profiles/0/streamProfileId")
                        .asText();
        var scene =
                write(
                        post("/algorithm/scenarios"),
                        auth,
                        Map.of(
                                "name",
                                "安全帽识别",
                                "category",
                                "PPE",
                                "scenarioCode",
                                "helmet_missing",
                                "defaults",
                                Map.of("confidence", 0.75, "hitRule", "CENTER")),
                        201);
        var draft =
                (ObjectNode)
                        json.readTree(
                                """
            {"name":"自动资源调度任务","cameraId":"","streamProfileId":"","runMode":"SHADOW",
             "schedule":{"mode":"CONTINUOUS","times":[],"shifts":[],"shutdowns":[]},"sampling":{"mode":"FPS","value":1},
             "inferenceResolution":{"width":1280,"height":720},
             "previewPolicy":"ON_DEMAND","evidence":{"saveAnnotatedImage":true,"saveRawImage":false,"preRecordSeconds":0,"postRecordSeconds":0},
             "defaultRegions":[],"scenarios":[{"taskScenarioId":"b1","scenarioId":"","trackFps":1,"hitRule":"CENTER","regionMode":"INHERIT","regions":[]}]}
            """);
        draft.put("cameraId", cameraId).put("streamProfileId", streamProfileId);
        ((ObjectNode) draft.at("/scenarios/0")).put("scenarioId", scene.get("id").asText());

        var createdTask =
                write(
                        post("/algorithm/tasks")
                                .header("Idempotency-Key", UUID.randomUUID().toString()),
                        auth,
                        draft,
                        201);
        String taskId = createdTask.path("taskId").asText();
        var validation = write(post("/algorithm/tasks/" + taskId + "/validate"), auth, null, 200);
        write(
                post("/algorithm/tasks/" + taskId + "/publish")
                        .header("Idempotency-Key", UUID.randomUUID().toString()),
                auth,
                Map.of(
                        "version",
                        createdTask.path("version").asText(),
                        "configurationDigest",
                        validation.path("configurationDigest").asText()),
                200);

        // Verify assignment went to idleNode (better resource headroom).
        assertThat(read("/algorithm/tasks?nodeId=" + idleNode, auth).path("total").asInt())
                .isEqualTo(1);
        assertThat(read("/algorithm/tasks?nodeId=" + busyNode, auth).path("total").asInt())
                .isEqualTo(0);

        // Non-blocking watch returns immediately when revision already changed.
        var asyncWatch =
                mvc.perform(
                                get("/internal/algo/v1/nodes/watch")
                                        .param("sinceRevision", "0")
                                        .param("seconds", "1")
                                        .header("X-Node-Id", idleNode)
                                        .header("Authorization", "Bearer " + idleToken)
                                        .header("X-Agent-Instance", instIdle))
                        .andExpect(
                                org.springframework.test.web.servlet.result.MockMvcResultMatchers
                                        .request()
                                        .asyncStarted())
                        .andReturn();
        var watchRes =
                mvc.perform(asyncDispatch(asyncWatch))
                        .andExpect(status().isOk())
                        .andReturn()
                        .getResponse();
        JsonNode watchJson = json.readTree(watchRes.getContentAsByteArray()).path("data");
        assertThat(watchJson.path("changed").asBoolean()).isTrue();
        long currentRev = watchJson.path("assignmentRevision").asLong();

        // Idle watch completes via watchTimer before Servlet AsyncContext timeout with HTTP 200.
        var idleWatch =
                mvc.perform(
                                get("/internal/algo/v1/nodes/watch")
                                        .param("sinceRevision", String.valueOf(currentRev))
                                        .param("seconds", "1")
                                        .header("X-Node-Id", idleNode)
                                        .header("Authorization", "Bearer " + idleToken)
                                        .header("X-Agent-Instance", instIdle))
                        .andExpect(
                                org.springframework.test.web.servlet.result.MockMvcResultMatchers
                                        .request()
                                        .asyncStarted())
                        .andReturn();
        // Wait for watchTimer (1s) to set result before asyncDispatch.
        idleWatch.getAsyncResult(3000);
        var idleWatchRes =
                mvc.perform(asyncDispatch(idleWatch))
                        .andExpect(status().isOk())
                        .andReturn()
                        .getResponse();
        assertThat(
                        json.readTree(idleWatchRes.getContentAsByteArray())
                                .at("/data/changed")
                                .asBoolean())
                .isFalse();

        // Simulate idleNode rejecting with CAPACITY_EXCEEDED -> cooldown -> sync reconciles to
        // busyNode.
        var idleSync =
                mvc.perform(
                                post("/internal/algo/v1/nodes/sync")
                                        .secure(false)
                                        .header("X-Node-Id", idleNode)
                                        .header("Authorization", "Bearer " + idleToken)
                                        .header("X-Agent-Instance", instIdle)
                                        .contentType("application/json")
                                        .content(
                                                json.writeValueAsBytes(
                                                        Map.of(
                                                                "instanceId",
                                                                instIdle,
                                                                "afterId",
                                                                0,
                                                                "afterVersion",
                                                                0))))
                        .andExpect(status().isOk())
                        .andReturn()
                        .getResponse();
        JsonNode assign = json.readTree(idleSync.getContentAsByteArray()).at("/assignments/0");
        mvc.perform(
                        post("/internal/algo/v1/assignments/"
                                        + assign.path("assignmentId").asText()
                                        + "/versions/"
                                        + assign.path("taskVersion").asLong()
                                        + "/receipts")
                                .secure(false)
                                .header("X-Node-Id", idleNode)
                                .header("Authorization", "Bearer " + idleToken)
                                .header("X-Agent-Instance", instIdle)
                                .contentType("application/json")
                                .content(
                                        json.writeValueAsBytes(
                                                Map.of(
                                                        "state",
                                                        "REJECTED",
                                                        "assignmentEpoch",
                                                        assign.path("assignmentEpoch").asLong(),
                                                        "sha256",
                                                        assign.path("sha256").asText(),
                                                        "reasonCode",
                                                        "CAPACITY_EXCEEDED"))))
                .andExpect(status().isOk());

        // Trigger reconcile via busyNode sync -> task re-dispatches onto busyNode.
        mvc.perform(
                        post("/internal/algo/v1/nodes/sync")
                                .secure(false)
                                .header("X-Node-Id", busyNode)
                                .header("Authorization", "Bearer " + busyToken)
                                .header("X-Agent-Instance", instBusy)
                                .contentType("application/json")
                                .content(
                                        json.writeValueAsBytes(
                                                Map.of(
                                                        "instanceId",
                                                        instBusy,
                                                        "afterId",
                                                        0,
                                                        "afterVersion",
                                                        0))))
                .andExpect(status().isOk());
        assertThat(read("/algorithm/tasks?nodeId=" + busyNode, auth).path("total").asInt())
                .isEqualTo(1);

        // In-place re-publish on busyNode succeeds even when busyNode's maxTasks is set to 1.
        var busyCurrent = read(registry + "/" + busyNode, auth);
        write(
                put(registry + "/" + busyNode),
                auth,
                Map.of(
                        "nodeId",
                        busyNode,
                        "name",
                        "高负载节点",
                        "protocol",
                        "http",
                        "host",
                        "127.0.0.1",
                        "port",
                        19101,
                        "maxTasks",
                        1,
                        "schedulable",
                        "ACTIVE",
                        "allowCredentialedStream",
                        true,
                        "version",
                        busyCurrent.path("version").asText()),
                200);
        var taskBeforeRepublish = read("/algorithm/tasks/" + taskId, auth);
        var updateDraft = draft.deepCopy();
        updateDraft.put("name", "自动资源调度任务-更新版");
        var updatedTask =
                write(
                        put("/algorithm/tasks/" + taskId + "/draft")
                                .header("Idempotency-Key", UUID.randomUUID().toString()),
                        auth,
                        Map.of(
                                "version",
                                taskBeforeRepublish.at("/task/version").asText(),
                                "draft",
                                updateDraft),
                        200);
        var revalidation = write(post("/algorithm/tasks/" + taskId + "/validate"), auth, null, 200);
        write(
                post("/algorithm/tasks/" + taskId + "/publish")
                        .header("Idempotency-Key", UUID.randomUUID().toString()),
                auth,
                Map.of(
                        "version",
                        updatedTask.path("version").asText(),
                        "configurationDigest",
                        revalidation.path("configurationDigest").asText()),
                200);
        assertThat(read("/algorithm/tasks?nodeId=" + busyNode, auth).path("total").asInt())
                .isEqualTo(1);
    }

    @Test
    void nodeOfflineClearsConflictImmediatelyWhilePreservingCompetingInstanceProtection()
            throws Exception {
        var auth = admin();
        String nodeId = "restart-edge-01";
        var createRes =
                mvc.perform(
                                post(registry)
                                        .session(auth.session())
                                        .header(auth.header(), auth.token())
                                        .contentType("application/json")
                                        .content(
                                                json.writeValueAsBytes(
                                                        Map.of(
                                                                "nodeId",
                                                                nodeId,
                                                                "name",
                                                                "重启测试节点",
                                                                "protocol",
                                                                "http",
                                                                "host",
                                                                "127.0.0.1",
                                                                "port",
                                                                8102))))
                        .andExpect(status().isCreated())
                        .andReturn();
        String token =
                json.readTree(createRes.getResponse().getContentAsByteArray())
                        .at("/data/accessToken")
                        .asText();

        UUID instanceOne = UUID.randomUUID();
        assertThat(
                        machineHttp(
                                nodeId,
                                token,
                                "register",
                                instanceOne,
                                Map.of(
                                        "instanceId",
                                        instanceOne,
                                        "taskSpecVersions",
                                        List.of("2.1", "2.2"),
                                        "scenarios",
                                        Map.of("helmet_missing", "standard-1"),
                                        "name",
                                        "重启测试节点")))
                .isEqualTo(200);
        assertThat(read(registry + "/" + nodeId, auth).path("connectionState").asText())
                .isEqualTo("ONLINE");

        // Competing live instance without graceful offline still receives 409 CONFLICT.
        UUID instanceTwo = UUID.randomUUID();
        Map<String, Object> regTwo =
                Map.of(
                        "instanceId",
                        instanceTwo,
                        "taskSpecVersions",
                        List.of("2.1", "2.2"),
                        "scenarios",
                        Map.of("helmet_missing", "standard-1"),
                        "name",
                        "重启测试节点");
        assertThat(machineHttp(nodeId, token, "register", instanceTwo, regTwo)).isEqualTo(409);

        // Stale/wrong instance cannot knock offline the active instance.
        assertThat(machineHttp(nodeId, token, "offline", instanceTwo, Map.of())).isEqualTo(200);
        assertThat(machineHttp(nodeId, token, "register", instanceTwo, regTwo)).isEqualTo(409);

        // Active instance graceful offline immediately marks node OFFLINE and unblocks instanceTwo.
        assertThat(machineHttp(nodeId, token, "offline", instanceOne, Map.of())).isEqualTo(200);
        assertThat(read(registry + "/" + nodeId, auth).path("connectionState").asText())
                .isEqualTo("OFFLINE");
        assertThat(machineHttp(nodeId, token, "register", instanceTwo, regTwo)).isEqualTo(200);
        assertThat(read(registry + "/" + nodeId, auth).path("connectionState").asText())
                .isEqualTo("ONLINE");
    }
}
