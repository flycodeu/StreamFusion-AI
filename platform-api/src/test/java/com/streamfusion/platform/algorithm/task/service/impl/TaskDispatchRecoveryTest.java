package com.streamfusion.platform.algorithm.task.service.impl;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.streamfusion.platform.algorithm.task.pojo.vo.SourceHealthVo;
import com.streamfusion.platform.common.util.PlatformTime;
import com.streamfusion.platform.support.CameraTestSupport;
import java.time.Instant;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.test.context.TestPropertySource;

@TestPropertySource(
        properties = {
            "platform.algorithm.node-tokens.a=test-credential-for-integration-only-0001",
            "platform.algorithm.node-tokens.b=test-credential-for-integration-only-0002",
            "platform.algorithm.credentialed-stream-nodes[0]=b",
            "platform.algorithm.reconcile-enabled=false"
        })
class TaskDispatchRecoveryTest extends CameraTestSupport {
    private record Agent(String id, UUID instance) {}

    private final Agent a = new Agent("a", UUID.randomUUID());
    private final Agent b = new Agent("b", UUID.randomUUID());
    private Csrf auth;
    private String path;
    private String cameraId;

    @BeforeEach
    void loginAndRegister() throws Exception {
        auth = admin();
        register(a, 200);
    }

    @Test
    void videoRequiresChannelGrantCapableNodeAndLiveRenewal() throws Exception {
        createTask(false, null);
        var channel = "/cameras/" + cameraId;
        var camera = read(channel, auth);
        assertThat(camera.required("recordingAllowed").asBoolean()).isFalse();
        var draft = read(path, auth).path("draft");
        ((ObjectNode) draft.path("evidence")).put("postRecordSeconds", 4);
        write(
                put(path + "/draft").header("Idempotency-Key", UUID.randomUUID()),
                auth,
                Map.of("version", version().get("version"), "draft", draft),
                200);
        var check = write(post(path + "/validate"), auth, Map.of(), 200);
        assertThat(check.path("issues").toString()).contains("scenarios[0].evidence");
        var grant = Map.of("version", camera.path("version").asText(), "recordingAllowed", true);
        write(put(channel), auth, grant, 200);
        write(put(channel), auth, grant, 409);
        assertThat(read(channel, auth).path("recordingAllowed").asBoolean()).isTrue();
        register(b, 200);
        machine(
                b,
                "/nodes/capabilities",
                Map.of(
                        "sequence",
                        1,
                        "sampledAt",
                        Instant.now().toString(),
                        "runtimeState",
                        "ONLINE",
                        "runningTasks",
                        0,
                        "models",
                        List.of(),
                        "alarmVideo",
                        true),
                200);
        check = write(post(path + "/validate"), auth, Map.of(), 200);
        assertThat(check.path("issues")).isEmpty();
        assertThat(check.at("/effective/scenarios/0/evidence/recordingAuthorized").asBoolean())
                .isTrue();
        action(
                "/publish",
                Map.of(
                        "version",
                        version().get("version"),
                        "configurationDigest",
                        check.get("configurationDigest")));
        assertThat(sync(a)).isEmpty();
        var assigned = sync(b).get(0);
        var run = startWorker(b, assigned);
        recordingAllowed(false);
        recordingAllowed(true);
        mvc.perform(
                        get("/internal/algo/v1" + address(assigned) + "/spec")
                                .secure(true)
                                .header("X-Node-Id", b.id())
                                .header(
                                        "Authorization",
                                        "Bearer test-credential-for-integration-only-0002")
                                .header("X-Agent-Instance", b.instance()))
                .andExpect(status().isConflict());
        machine(b, address(assigned) + "/stream", Map.of(), 409);
        assertThat(receipt(b, assigned, "RUNNING", run).at("/data/state").asText())
                .isEqualTo("REVOKING");
        assertThat(sync(b).at("/0/desiredState").asText()).isEqualTo("STOPPED");
    }

    @Test
    void revokingCameraRecordingLeavesImageOnlyAssignmentRunning() throws Exception {
        createTask(false, null);
        recordingAllowed(true);
        publish();
        var assigned = sync(a).get(0);
        var run = startWorker(a, assigned);
        recordingAllowed(false);
        assertThat(receipt(a, assigned, "RUNNING", run).at("/data/state").asText())
                .isEqualTo("RUNNING");
    }

    private void recordingAllowed(boolean allowed) throws Exception {
        var channel = "/cameras/" + cameraId;
        write(
                put(channel),
                auth,
                Map.of(
                        "version",
                        read(channel, auth).path("version").asText(),
                        "recordingAllowed",
                        allowed),
                200);
    }

    @Test
    void frameDraftChecksHoldAgainstSamplesAndLastSampleAgainstNextTrigger() throws Exception {
        createTask(false, null);
        var draft = read(path, auth).path("draft");
        ((ObjectNode) draft.path("schedule"))
                .put("mode", "INTERVAL")
                .put("intervalSeconds", 60)
                .put("observeFrames", 3)
                .put("timeoutSeconds", 15);
        for (int hold : List.of(2, 5, 0)) {
            if (hold == 0) ((ObjectNode) draft.path("schedule")).put("intervalSeconds", 2);
            ((ObjectNode) draft.at("/scenarios/0")).put("holdSeconds", hold);
            write(
                    put(path + "/draft").header("Idempotency-Key", UUID.randomUUID()),
                    auth,
                    Map.of("version", version().get("version"), "draft", draft),
                    200);
            var issues = write(post(path + "/validate"), auth, Map.of(), 200).path("issues");
            assertThat(issues.size()).isEqualTo(hold == 2 ? 0 : 1);
            if (hold == 5) assertThat(issues.toString()).contains("holdSeconds");
            if (hold == 0) assertThat(issues.toString()).contains("sampling");
        }
    }

    @Test
    void exactSamplingIntervalCoversHoldButCannotEndAtTheTimeout() throws Exception {
        createTask(false, null);
        var draft = read(path, auth).path("draft");
        var schedule = (ObjectNode) draft.path("schedule");
        schedule.put("mode", "INTERVAL").put("intervalSeconds", 120).put("observeFrames", 2);
        ((ObjectNode) draft.path("sampling")).put("mode", "EVERY_N_SECONDS").put("value", 93);
        ((ObjectNode) draft.at("/scenarios/0")).put("holdSeconds", 93);
        for (int timeout : List.of(94, 93)) {
            schedule.put("timeoutSeconds", timeout);
            write(
                    put(path + "/draft").header("Idempotency-Key", UUID.randomUUID()),
                    auth,
                    Map.of("version", version().get("version"), "draft", draft),
                    200);
            var issues = write(post(path + "/validate"), auth, Map.of(), 200).path("issues");
            assertThat(issues.size()).isEqualTo(timeout == 94 ? 0 : 1);
            if (timeout == 93) assertThat(issues.toString()).contains("sampling");
        }
    }

    @Test
    void sourceHealthBelongsOnlyToCurrentRunAndCannotRenewLease() throws Exception {
        createTask(false, null);
        publish();
        var assignment = sync(a).get(0);
        var run = startWorker(a, assignment).toString();
        var lease = read(path + "/runs", auth).at("/0/leaseUntil");
        var interrupted = Instant.now().truncatedTo(java.time.temporal.ChronoUnit.MICROS);
        var sample =
                json.createObjectNode()
                        .put("assignmentId", assignment.path("assignmentId").asText())
                        .put("taskVersion", assignment.path("taskVersion").asLong())
                        .put("assignmentEpoch", assignment.path("assignmentEpoch").asLong())
                        .put("runId", run)
                        .put("sequence", 1)
                        .put("sourceState", "RECONNECTING")
                        .put("reasonCode", "STREAM_INTERRUPTED")
                        .put("changedAt", interrupted.toString())
                        .put("interruptedAt", interrupted.toString())
                        .put("lastFrameAt", interrupted.minusSeconds(1).toString())
                        .put("lastObservedAt", interrupted.minusSeconds(2).toString());
        assertThat(health(new Agent("a", UUID.randomUUID()), sample)).isEmpty();
        assertThat(health(b, sample)).isEmpty();
        assertThat(
                        health(
                                a,
                                sample.deepCopy().put("taskVersion", 2),
                                sample.deepCopy()
                                        .put(
                                                "assignmentEpoch",
                                                assignment.path("assignmentEpoch").asLong() + 1),
                                sample.deepCopy().put("runId", UUID.randomUUID().toString())))
                .isEmpty();
        assertThat(read(path, auth).at("/task/sourceHealth").isNull()).isTrue();
        assertThat(health(a, sample.deepCopy().put("assignmentId", "1"), sample).get(0).asText())
                .isEqualTo(run);
        var task = read(path, auth).path("task");
        assertThat(task.path("actualState").asText()).isEqualTo("RUNNING");
        var current = task.path("sourceHealth");
        assertThat(current.path("sourceState").asText()).isEqualTo("RECONNECTING");
        assertThat(LocalDateTime.parse(current.path("interruptedAt").asText()))
                .isEqualTo(PlatformTime.ofInstant(interrupted));
        assertThat(read("/algorithm/tasks", auth).at("/items/0/sourceHealth")).isEqualTo(current);
        var saved = json.treeToValue(current, SourceHealthVo.class);
        assertThat(saved.at(saved.reportedAt().plusSeconds(29))).isSameAs(saved);
        assertThat(saved.at(saved.reportedAt().plusSeconds(30)).sourceState()).isEqualTo("UNKNOWN");
        var recovered =
                sample.deepCopy()
                        .put("sourceState", "HEALTHY")
                        .putNull("reasonCode")
                        .put("recoveredAt", Instant.now().toString());
        assertThat(health(a, recovered).path(0).asText()).isEqualTo(run);
        assertThat(read(path, auth).at("/task/sourceHealth")).isEqualTo(current);
        health(a, recovered.put("sequence", 2));
        assertThat(health(a, sample)).isEmpty();
        assertThat(read(path, auth).at("/task/sourceHealth/sourceState").asText())
                .isEqualTo("HEALTHY");
        assertThat(read(path + "/runs", auth).at("/0/leaseUntil")).isEqualTo(lease);
        expireLease();
        assertThat(health(a, sample.put("sequence", 3))).isEmpty();
        assertThat(read(path, auth).at("/task/sourceHealth").isNull()).isTrue();
    }

    private JsonNode health(Agent agent, ObjectNode... rows) throws Exception {
        return machine(agent, "/nodes/source-health", Map.of("items", rows), 200).path("data");
    }

    @Test
    void rejectsInvalidSourceHealthWithoutSavingUnboundedOrSensitiveFields() throws Exception {
        machine(a, "/nodes/source-health", Map.of("items", List.of()), 400);
        var sample =
                Map.of(
                        "assignmentId",
                        "1",
                        "taskVersion",
                        1,
                        "assignmentEpoch",
                        1,
                        "runId",
                        UUID.randomUUID().toString(),
                        "sourceState",
                        "HEALTHY",
                        "changedAt",
                        Instant.now().toString(),
                        "sequence",
                        1);
        machine(
                a,
                "/nodes/source-health",
                Map.of("items", java.util.Collections.nCopies(65, sample)),
                400);
        ObjectNode invalid = json.valueToTree(sample);
        invalid.put("reasonCode", "rtsp://not-a-code");
        machine(a, "/nodes/source-health", Map.of("items", List.of(invalid)), 400);
    }

    @Test
    void replacementDoesNotInheritUnacknowledgeableRevocations() throws Exception {
        createTask(false, null);
        publish();
        var first = sync(a).get(0);
        var original = startWorker(a, first);
        var replacement = new Agent("a", UUID.randomUUID());
        machine(a, "/nodes/offline", Map.of(), 200);
        register(replacement, 409);
        expireLease();
        register(replacement, 200);
        var next = sync(replacement).get(0);
        assertThat(next.path("assignmentEpoch").asLong())
                .isGreaterThan(first.path("assignmentEpoch").asLong());
        var run = startWorker(replacement, next);
        action("/stop", version());
        write(delete("/nodes/registry/a"), auth, null, 409);
        receipt(replacement, next, "STOPPED", run);
        assertThat(sync(replacement)).isEmpty();
        assertThat(read(path, auth).at("/task/actualState").asText()).isEqualTo("STOPPED");
        var history = read(path + "/runs", auth);
        assertThat(history.at("/0/state").asText()).isEqualTo("STOPPED");
        assertThat(history.at("/1/state").asText()).isEqualTo("LEASE_EXPIRED");
        assertThat(history.at("/1/runId").asText()).isEqualTo(original.toString());
        checkLateResults(replacement, first, original);
        // Older releases stored STOPPING despite the current instance's STOPPED receipt.
        jdbc.update(
                "UPDATE algo_task SET actual_state='STOPPING',active_assignment_id=? WHERE id=?",
                next.get("assignmentId").asLong(),
                next.get("taskId").asLong());
        assertThat(read(path, auth).at("/task/actualState").asText()).isEqualTo("STOPPED");
        write(delete("/nodes/registry/a"), auth, null, 200);
        assertThat(read(path + "/runs", auth).size()).isEqualTo(2);
        assertThat(read(path, auth).at("/task/actualState").asText()).isEqualTo("STOPPED");
    }

    @Test
    void revokedBeforeRestartRetainsExpiryUntilLateAcknowledgementOrReplacement() throws Exception {
        createTask(false, null);
        publish();
        var first = sync(a).get(0);
        startWorker(a, first);
        var stopped = action("/stop", version());
        expireLease();
        assertThat(sync(a).at("/0/desiredState").asText()).isEqualTo("STOPPED");
        write(delete("/nodes/registry/a"), auth, null, 409);
        machine(a, "/nodes/offline", Map.of(), 200);
        var replacement = new Agent("a", UUID.randomUUID());
        register(replacement, 200);
        assertThat(sync(replacement)).isEmpty();
        assertThat(
                        read("/algorithm/operations/" + stopped.path("operationId").asText(), auth)
                                .path("cleanupState")
                                .asText())
                .isEqualTo("LEASE_EXPIRED");
        write(delete("/nodes/registry/a"), auth, null, 200);
    }

    @Test
    void automaticDispatchSkipsForbiddenNodeAndChecksAgainAfterPermissionChange() throws Exception {
        register(b, 200);
        createTask(true, null);
        publish();
        assertThat(sync(a)).isEmpty();
        var first = sync(b).get(0);
        receipt(b, first, "ACCEPTED", null);
        machine(b, address(first) + "/stream", Map.of(), 200);
        // A profile setting overrides the static grant even for an already assigned node.
        profile("b", false);
        machine(b, address(first) + "/stream", Map.of(), 403);
        var failure = report(first, "FAILED").put("reasonCode", "STREAM_FORBIDDEN");
        machine(b, address(first) + "/receipts", failure, 200);
        assertThat(sync(a)).isEmpty();
        assertThat(sync(b)).isEmpty();
        assertThat(read(path, auth).at("/task/actualState").asText()).isEqualTo("WAITING_NODE");
        assertThat(read(path + "/runs", auth).size()).isOne();
        profile("a", true);
        var next = sync(a).get(0);
        assertThat(next.path("assignmentEpoch").asLong()).isEqualTo(2);
        receipt(a, next, "ACCEPTED", null);
        machine(a, address(next) + "/stream", Map.of(), 200);
    }

    @Test
    void pinnedNodeWithoutMediaPermissionIsRejectedBeforePublishing() throws Exception {
        register(b, 200);
        createTask(true, "a");
        var issue = write(post(path + "/validate"), auth, Map.of(), 200).at("/issues/0");
        assertThat(issue.path("path").asText()).isEqualTo("targetNodeId");
        assertThat(issue.path("message").asText()).contains("凭据");
        write(
                post(path + "/publish").header("Idempotency-Key", UUID.randomUUID()),
                auth,
                version(),
                400);
        assertThat(sync(a)).isEmpty();
        assertThat(sync(b)).isEmpty();
    }

    private void createTask(boolean credentialed, String target) throws Exception {
        var source = json.valueToTree(sourceBody(requestId()));
        if (credentialed) {
            ((ObjectNode) source.at("/endpoints/0"))
                    .put("authMode", "DRIVER_NEGOTIATED")
                    .put("credentialPurpose", "RTSP");
            var credential =
                    ((ObjectNode) source)
                            .putArray("credentials")
                            .addObject()
                            .put("purpose", "RTSP");
            credential.putObject("username").put("action", "REPLACE").put("value", "fixture-user");
            credential
                    .putObject("password")
                    .put("action", "REPLACE")
                    .put("value", "fixture-password");
        }
        var saved = write(post("/camera-sources"), auth, source, 201);
        cameraId = camera(auth, saved.path("sourceId").asText(), "测试通道").path("cameraId").asText();
        var group = write(post("/camera-groups"), auth, Map.of("name", "测试组"), 201);
        placeChannelDevice(auth, cameraId, group.path("groupId").asText());
        var scene =
                write(
                        post("/algorithm/scenarios"),
                        auth,
                        Map.of("name", "积水", "category", "PPE", "scenarioCode", "water_pool"),
                        201);
        var draft =
                (ObjectNode)
                        json.readTree(
                                """
            {"name":"节点调度","runMode":"SHADOW","previewPolicy":"ON_DEMAND",
             "schedule":{"mode":"CONTINUOUS","times":[],"shifts":[],"shutdowns":[]},"sampling":{"mode":"FPS","value":1},
             "evidence":{"saveAnnotatedImage":true,"saveRawImage":false,"preRecordSeconds":0,"postRecordSeconds":0},
             "defaultRegions":[],"scenarios":[{"taskScenarioId":"b1","trackFps":1,"regionMode":"INHERIT","regions":[]}]}
            """);
        draft.put("cameraId", cameraId)
                .put("targetNodeId", target)
                .set(
                        "streamProfileId",
                        read("/preview/channels/" + cameraId, auth)
                                .at("/profiles/0/streamProfileId"));
        ((ObjectNode) draft.at("/scenarios/0")).set("scenarioId", scene.get("id"));
        var created =
                write(
                        post("/algorithm/tasks").header("Idempotency-Key", UUID.randomUUID()),
                        auth,
                        draft,
                        201);
        path = "/algorithm/tasks/" + created.get("taskId").asText();
    }

    private void profile(String node, boolean allowed) {
        jdbc.update(
                """
            INSERT INTO algo_node_profile(node_id,display_name,management_protocol,management_host,management_port,allow_credentialed_stream)
            VALUES (?,?,?,?,?,?)
            """,
                node,
                node,
                "http",
                "127.0.0.1",
                8100,
                allowed);
    }

    private void expireLease() {
        jdbc.update(
                "UPDATE algo_task_assignment SET lease_until=DATEADD('MICROSECOND',1,started_at) WHERE state IN ('RUNNING','REVOKING')");
    }

    private void checkLateResults(Agent sender, JsonNode assignment, UUID run) throws Exception {
        var start =
                PlatformTime.toInstant(
                        jdbc.queryForObject(
                                "SELECT started_at FROM algo_task_assignment WHERE run_id=?",
                                LocalDateTime.class,
                                run.toString()));
        var event =
                (ObjectNode)
                        json.readTree(
                                """
                {"operation":"OPEN","revision":1,"bindingId":"b1","scenarioCode":"water_pool",
                 "reasonCode":"WATER_DETECTED","subjectKey":"label:water","timeSource":"NODE_OBSERVED",
                 "confidence":0.9,"sourceWidth":64,"sourceHeight":48,"totalBoxCount":0,"boxes":[]}
                """);
        event.put("cameraId", cameraId).put("runId", run.toString());
        for (var key : List.of("taskId", "assignmentId", "assignmentEpoch", "taskVersion"))
            event.set(key, assignment.required(key));
        event.putObject("evidence")
                .putObject("annotated")
                .put("state", "PENDING")
                .put("evidenceId", UUID.randomUUID().toString());
        event.put("eventId", UUID.randomUUID().toString()).put("observedAt", start.toString());
        var late =
                event.deepCopy()
                        .put("eventId", UUID.randomUUID().toString())
                        .put("observedAt", start.plusNanos(1000).toString());
        ((ObjectNode) late.at("/evidence/annotated"))
                .put("evidenceId", UUID.randomUUID().toString());
        var batch =
                request(
                        sender,
                        "/internal/algo/v2/events/batch",
                        Map.of("schemaVersion", "2.0", "items", List.of(event, late)),
                        200);
        assertThat(batch.at("/data/items/0/status").asText()).isEqualTo("ACCEPTED");
        assertThat(batch.at("/data/items/1/status").asText()).isEqualTo("REJECTED");
        assertThat(read(path, auth).at("/task/actualState").asText()).isEqualTo("STOPPED");
    }

    private Map<String, String> version() throws Exception {
        return Map.of("version", read(path, auth).at("/task/version").asText());
    }

    private JsonNode action(String suffix, Object body) throws Exception {
        return write(
                post(path + suffix).header("Idempotency-Key", UUID.randomUUID()), auth, body, 200);
    }

    private void publish() throws Exception {
        var check = write(post(path + "/validate"), auth, Map.of(), 200);
        assertThat(check.path("issues")).isEmpty();
        action(
                "/publish",
                Map.of("version", "0", "configurationDigest", check.get("configurationDigest")));
    }

    private void register(Agent node, int expected) throws Exception {
        machine(
                node,
                "/nodes/register",
                Map.of(
                        "name",
                        node.id(),
                        "instanceId",
                        node.instance(),
                        "scenarios",
                        Map.of("water_pool", "standard-1"),
                        "taskSpecVersions",
                        List.of("2.2")),
                expected);
    }

    private JsonNode sync(Agent node) throws Exception {
        return machine(node, "/nodes/sync", Map.of("instanceId", node.instance()), 200)
                .path("assignments");
    }

    private UUID startWorker(Agent node, JsonNode assignment) throws Exception {
        var accepted = receipt(node, assignment, "ACCEPTED", null);
        var run = UUID.randomUUID();
        var running =
                report(assignment, "RUNNING")
                        .put("runId", run.toString())
                        .put(
                                "observedAt",
                                Instant.parse(accepted.at("/data/leaseExpiresAt").asText())
                                        .minusSeconds(45)
                                        .toString());
        machine(node, address(assignment) + "/receipts", running, 200);
        return run;
    }

    private String address(JsonNode assignment) {
        return "/assignments/"
                + assignment.get("assignmentId").asText()
                + "/versions/"
                + assignment.get("taskVersion").asText();
    }

    private ObjectNode report(JsonNode assignment, String state) {
        return json.createObjectNode()
                .put("state", state)
                .put("assignmentEpoch", assignment.get("assignmentEpoch").asLong())
                .put("sha256", assignment.get("sha256").asText());
    }

    private JsonNode receipt(Agent node, JsonNode assignment, String state, UUID run)
            throws Exception {
        var body = report(assignment, state);
        if (run != null) body.put("runId", run.toString());
        return machine(node, address(assignment) + "/receipts", body, 200);
    }

    private JsonNode machine(Agent node, String uri, Object body, int expected) throws Exception {
        return request(node, "/internal/algo/v1" + uri, body, expected);
    }

    private JsonNode request(Agent node, String uri, Object body, int expected) throws Exception {
        String token =
                "test-credential-for-integration-only-000" + (node.id().equals("a") ? "1" : "2");
        var response =
                mvc.perform(
                                post(uri)
                                        .secure(true)
                                        .header("X-Node-Id", node.id())
                                        .header("Authorization", "Bearer " + token)
                                        .header("X-Agent-Instance", node.instance())
                                        .contentType("application/json")
                                        .content(json.writeValueAsBytes(body)))
                        .andExpect(status().is(expected))
                        .andReturn()
                        .getResponse();
        return json.readTree(response.getContentAsByteArray());
    }
}
