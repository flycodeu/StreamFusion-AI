package com.streamfusion.platform.algorithm.result;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.streamfusion.platform.algorithm.task.service.impl.ResultMediaLocations;
import com.streamfusion.platform.common.util.PlatformTime;
import com.streamfusion.platform.storage.s3.S3Signature;
import com.streamfusion.platform.storage.s3.StorageNetwork;
import com.streamfusion.platform.support.CameraTestSupport;
import java.net.InetAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

@TestPropertySource(
        properties = "platform.algorithm.node-tokens.edge=video-integration-token-for-test-0001")
class VideoEvidenceIntegrationTest extends CameraTestSupport {
    @MockitoBean StorageNetwork network;
    @MockitoBean ResultMediaLocations locations;
    @Autowired Clock clock;
    private final UUID instance = UUID.randomUUID(),
            run = UUID.randomUUID(),
            event = UUID.randomUUID(),
            evidence = UUID.randomUUID();
    private static final String INGEST = "/internal/algo/v2/events/video";
    private final String detail = "/algorithm/events/" + event;
    private final String play = detail + "/video";
    private final byte[] data = new byte[128 * 1024 + 5];
    private VideoEvidenceStoreStub store;
    private Csrf admin;
    private ObjectNode report;
    private String camera;

    @BeforeEach
    void createAlarm() throws Exception {
        admin = admin();
        camera =
                camera(admin, source(admin).path("sourceId").asText(), "录像测试")
                        .path("cameraId")
                        .asText();
        var now = PlatformTime.nowMicros(clock);
        var observed = now.minusSeconds(12);
        var spec =
                json.createObjectNode()
                        .put("schemaVersion", "2.2")
                        .put("sourceOrigin", "PLATFORM")
                        .put(
                                "scheduleAnchor",
                                PlatformTime.toInstant(now.minusMinutes(1)).toString());
        spec.set(
                "schedule",
                json.readTree(
                        """
                {"mode":"CONTINUOUS","shifts":[],"shutdowns":[],"times":[]}
                """));
        spec.putArray("scenarios")
                .addObject()
                .put("taskScenarioId", "detector")
                .put("scenarioCode", "fire_detect")
                .putObject("evidence")
                .put("recordingAuthorized", true)
                .put("preRecordSeconds", 4)
                .put("postRecordSeconds", 6);
        jdbc.update(
                "INSERT INTO algo_node(node_id,instance_id,name,scenario_codes,last_heartbeat_at) VALUES('edge',?,'边缘节点','{}',?)",
                instance.toString(),
                now);
        jdbc.update(
                "INSERT INTO algo_task(id,camera_id,name,desired_state,actual_state,created_by,updated_by,updated_at) VALUES(507,?,'巡检','STOPPED','STOPPED',1,1,?)",
                camera,
                now);
        jdbc.update(
                "INSERT INTO algo_task_version(task_id,task_version,camera_id,config_json,published_by,published_at) VALUES(507,1,?,'{}',1,?)",
                camera,
                now);
        jdbc.update(
                """
                INSERT INTO algo_task_assignment(id,task_id,task_version,epoch,node_id,instance_id,spec_text,spec_sha256,state,run_id,started_at,lease_until,stopped_at)
                VALUES(508,507,1,1,'edge',?,?,?,'STOPPED',?,?,?,?)
                """,
                instance.toString(),
                spec.toString(),
                S3Signature.hash(spec.toString().getBytes(StandardCharsets.UTF_8)),
                run.toString(),
                now.minusSeconds(30),
                now.plusSeconds(15),
                now.minusSeconds(5));
        jdbc.update(
                """
                INSERT INTO algo_task_result(event_id,assignment_id,task_version,binding_id,task_name,camera_name,scenario_name,
                  scenario_code,run_mode,observed_at,task_id,camera_id,run_id,assignment_epoch,source_node_id,source_instance_id,last_revision,annotated_state)
                VALUES(?,508,1,'detector','巡检','录像测试','火焰','fire_detect','PRODUCTION',?,507,?,?,1,'edge',?,1,'PENDING')
                """,
                event.toString(),
                observed,
                camera,
                run.toString(),
                instance.toString());
        for (int i = 0; i < data.length; i++) data[i] = (byte) i;
        report =
                json.createObjectNode()
                        .put("schemaVersion", "1.0")
                        .put("eventId", event.toString())
                        .put("runId", run.toString())
                        .put("bindingId", "detector")
                        .put("evidenceId", evidence.toString())
                        .put("state", "READY")
                        .put("preMs", 4000)
                        .put("postMs", 6000)
                        .put("sizeBytes", data.length)
                        .put("sha256", S3Signature.hash(data));
    }

    private void startStore() throws Exception {
        when(network.resolve(any(), anyString())).thenReturn(InetAddress.getLoopbackAddress());
        store = new VideoEvidenceStoreStub();
        store.serve("videos/" + event + "/" + evidence + ".mp4", "video/mp4", data);
        long id =
                write(
                                post("/storage/instances"),
                                admin,
                                Map.of(
                                        "name",
                                        "录像存储",
                                        "endpoint",
                                        store.endpoint(),
                                        "accessKey",
                                        Map.of("action", "REPLACE", "value", "fixture-access"),
                                        "secretKey",
                                        Map.of("action", "REPLACE", "value", "fixture-secret"),
                                        "scopes",
                                        List.of(
                                                Map.of(
                                                        "bucket",
                                                        "fixture-results",
                                                        "prefix",
                                                        "videos/")),
                                        "idempotencyKey",
                                        UUID.randomUUID().toString()),
                                201)
                        .path("instanceId")
                        .asLong();
        when(locations.nodes())
                .thenReturn(
                        Map.of("edge", new ResultMediaLocations.Location(id, "fixture-results")));
    }

    @AfterEach
    void closeStore() {
        if (store != null) store.close();
    }

    @Test
    @EnabledIfEnvironmentVariable(named = "SF_RESULT_VIDEO_FIXTURE", matches = ".+")
    void consumesFreshAgentBatchesAndPlaysOriginalRuntimeClip() throws Exception {
        startStore();
        var root = Path.of(System.getenv("SF_RESULT_VIDEO_FIXTURE"));
        var wire = json.readTree(root.resolve("agent-wire.json").toFile());
        var runtime = root.resolve("gpu-video");
        var spec = json.readTree(runtime.resolve("spec.json").toFile());
        var start = PlatformTime.ofInstant(Instant.parse(spec.path("scheduleAnchor").asText()));
        jdbc.update(
                """
                UPDATE algo_task_assignment SET spec_text=?,spec_sha256=?,run_id=?,started_at=?,stopped_at=?,lease_until=? WHERE id=508
                """,
                spec.toString(),
                S3Signature.hash(spec.toString().getBytes(StandardCharsets.UTF_8)),
                wire.at("/0/runId").asText(),
                start,
                start.plusSeconds(60),
                start.plusSeconds(75));
        for (int i : List.of(0, 3)) {
            // Map only the local database identifiers. The two evidence messages remain unchanged.
            var open =
                    ((ObjectNode) wire.get(i))
                            .put("cameraId", camera)
                            .put("assignmentId", "508")
                            .put("taskId", "507");
            var image = wire.get(i + 1).at("/evidence/annotated");
            var video = (ObjectNode) wire.get(i + 2);
            var parsed = json.treeToValue(video, VideoEvidence.Report.class);
            var files =
                    runtime.resolve("evidence-staging")
                            .resolve(parsed.runId().toString())
                            .resolve(parsed.eventId().toString());
            var jpeg = files.resolve(UUID.fromString(image.path("evidenceId").asText()) + ".jpg");
            store.serve(image.path("objectKey").asText(), "image/jpeg", Files.readAllBytes(jpeg));
            var batch = json.createObjectNode().put("schemaVersion", "2.0");
            batch.putArray("items").add(open).add(wire.get(i + 1));
            mvc.perform(machine("/internal/algo/v2/events/batch", batch, instance))
                    .andExpect(jsonPath("$.data.items[0].status").value("ACCEPTED"))
                    .andExpect(jsonPath("$.data.items[1].status").value("ACCEPTED"));
            var uri = "/algorithm/events/" + parsed.eventId();
            if (parsed.missing()) {
                assertThat(send(video)).isEqualTo("ACCEPTED");
                assertThat(read(uri, admin).at("/video/errorCode").asText())
                        .isEqualTo("VIDEO_QUEUE_FULL");
                mvc.perform(get(uri + "/video").session(admin.session()))
                        .andExpect(status().isNotFound());
            } else {
                assertThat(authorize(video)).isEqualTo("AUTHORIZED");
                var clip = Files.readAllBytes(files.resolve(parsed.evidenceId() + ".mp4"));
                store.serve(parsed.key(), VideoEvidence.CONTENT_TYPE, clip);
                assertThat(send(video)).isEqualTo("ACCEPTED");
                assertThat(read(uri, admin).at("/video/state").asText()).isEqualTo("PARTIAL");
                var result = mvc.perform(get(uri + "/video").session(admin.session())).andReturn();
                mvc.perform(asyncDispatch(result))
                        .andExpect(status().isOk())
                        .andExpect(content().bytes(clip));
            }
        }
    }

    @Test
    void acceptsAfterStopAndChecksIntegrityReplayRangeAndCurrentCameraScope() throws Exception {
        startStore();
        assertThat(authorize(report)).isEqualTo("AUTHORIZED");
        assertThat(store.requests()).isZero();
        assertThat(read(detail, admin).hasNonNull("video")).isFalse();
        assertThat(send(report.deepCopy().put("sha256", "f".repeat(64)))).isEqualTo("RETRY");
        assertThat(send(report)).isEqualTo("ACCEPTED");
        int before = store.requests();
        assertThat(authorize(report)).isEqualTo("DUPLICATE");
        assertThat(send(report)).isEqualTo("DUPLICATE");
        assertThat(send(report.deepCopy().put("sha256", "f".repeat(64)))).isEqualTo("REJECTED");
        assertThat(read(detail, admin).path("video").path("url").asText()).isEqualTo("/api" + play);
        var detailJson = read(detail, admin).toString();
        assertThat(detailJson)
                .doesNotContain("videoJson", "fixture-results", "fixture-1", "objectVersionId");
        assertThat(read(detail, admin).path("lastRevision").asInt()).isEqualTo(1);
        mvc.perform(get(play).session(admin.session()).header("Range", "bytes=999999-"))
                .andExpect(status().isRequestedRangeNotSatisfiable());
        assertThat(store.requests()).isEqualTo(before);
        var full =
                mvc.perform(get(play).session(admin.session()))
                        .andExpect(request().asyncStarted())
                        .andReturn();
        mvc.perform(asyncDispatch(full))
                .andExpect(status().isOk())
                .andExpect(content().contentType("video/mp4"))
                .andExpect(content().bytes(data));
        var part =
                mvc.perform(get(play).session(admin.session()).header("Range", "bytes=4-13"))
                        .andExpect(request().asyncStarted())
                        .andReturn();
        mvc.perform(asyncDispatch(part))
                .andExpect(status().isPartialContent())
                .andExpect(header().string("Content-Range", "bytes 4-13/" + data.length))
                .andExpect(content().bytes(Arrays.copyOfRange(data, 4, 14)));
        mvc.perform(get(play).session(admin.session()).header("Range", "bytes=20-29"))
                .andExpect(status().isRequestedRangeNotSatisfiable());
        store.changeEtag();
        mvc.perform(get(play).session(admin.session())).andExpect(status().isConflict());
        before = store.requests();
        var outsider = viewerWithoutCamera();
        mvc.perform(get(play).session(outsider.session())).andExpect(status().isNotFound());
        assertThat(store.requests()).isEqualTo(before);
        jdbc.update(
                "UPDATE algo_task_result SET video_json=? WHERE event_id=?",
                json.createObjectNode().set("report", report).toString(),
                event.toString());
        mvc.perform(get(play).session(admin.session())).andExpect(status().isConflict());
        assertThat(store.requests()).isEqualTo(before);
    }

    private Csrf viewerWithoutCamera() throws Exception {
        jdbc.update("INSERT INTO sys_role(id,code,name) VALUES(8910,'VIDEO_READER','录像查看')");
        jdbc.update(
                "INSERT INTO sys_role_menu(role_id,menu_id) SELECT 8910,id FROM sys_menu WHERE module_key='algorithm_result'");
        var id =
                write(post("/user"), admin, Map.of("username", "VideoViewer"), 201)
                        .path("id")
                        .asLong();
        jdbc.update("UPDATE sys_user SET status=1,must_change_password=FALSE WHERE id=?", id);
        jdbc.update("INSERT INTO sys_user_role(user_id,role_id) VALUES(?,8910)", id);
        return login("VideoViewer", "Initial1!");
    }

    @Test
    void rechecksRevocationWhenStorageVerificationRacesTheCameraWrite() throws Exception {
        startStore();
        store.onHead =
                () ->
                        jdbc.update(
                                "UPDATE algo_task_assignment SET video_revoked_at=DATEADD('SECOND',-4,stopped_at)");
        assertThat(send(report)).isEqualTo("REJECTED");
        assertThat(store.requests()).isPositive();
        assertThat(read(detail, admin).hasNonNull("video")).isFalse();
    }

    @Test
    void acceptsLateClipsThroughTheRevocationBoundaryOnly() throws Exception {
        startStore();
        jdbc.update(
                "UPDATE algo_task_assignment SET video_revoked_at=DATEADD('SECOND',-4,stopped_at)");
        var partial = report.put("state", "PARTIAL").put("postMs", 3001);
        assertThat(authorize(partial)).isEqualTo("REJECTED");
        assertThat(send(partial)).isEqualTo("REJECTED");
        assertThat(store.requests()).isZero();
        assertThat(authorize(partial.put("postMs", 3000))).isEqualTo("AUTHORIZED");
        assertThat(send(partial)).isEqualTo("ACCEPTED");
    }

    @Test
    void partialNeedsActualShortfallAndRemainsPlayable() throws Exception {
        startStore();
        assertThat(send(report.put("state", "PARTIAL"))).isEqualTo("REJECTED");
        assertThat(send(report.put("postMs", 6100))).isEqualTo("REJECTED");
        assertThat(store.requests()).isZero();
        assertThat(send(report.put("postMs", 2000))).isEqualTo("ACCEPTED");
        assertThat(read(detail, admin).at("/video/state").asText()).isEqualTo("PARTIAL");
        var full =
                mvc.perform(get(play).session(admin.session()))
                        .andExpect(request().asyncStarted())
                        .andReturn();
        mvc.perform(asyncDispatch(full))
                .andExpect(status().isOk())
                .andExpect(content().bytes(data));
    }

    @Test
    void missingIsIdempotentWithoutStorage() throws Exception {
        report.put("state", "MISSING")
                .put("preMs", 0)
                .put("postMs", 0)
                .remove(List.of("sizeBytes", "sha256"));
        assertThat(send(report)).isEqualTo("REJECTED");
        assertThat(send(report.put("errorCode", "ENCODE_FAILED"))).isEqualTo("ACCEPTED");
        assertThat(send(report)).isEqualTo("DUPLICATE");
        assertThat(read(detail, admin).at("/video/errorCode").asText()).isEqualTo("ENCODE_FAILED");
        mvc.perform(get(play).session(admin.session())).andExpect(status().isNotFound());
    }

    @Test
    void preRollMayStartAtAcceptanceAndConcurrentReceiptsCommitOnce() throws Exception {
        startStore();
        jdbc.update(
                "UPDATE algo_task_assignment SET accepted_at=DATEADD('SECOND',-11,stopped_at),started_at=DATEADD('SECOND',-7,stopped_at)");
        try (var executor = Executors.newFixedThreadPool(2)) {
            var first = executor.submit(() -> send(report));
            var second = executor.submit(() -> send(report));
            assertThat(List.of(first.get(10, TimeUnit.SECONDS), second.get(10, TimeUnit.SECONDS)))
                    .containsExactlyInAnyOrder("ACCEPTED", "DUPLICATE");
        }
    }

    @Test
    void requiresOriginalBindingAlarmGrantAndTimeWindowBeforeReadingStorage() throws Exception {
        startStore();
        mvc.perform(post(INGEST).contentType("application/json").content(report.toString()))
                .andExpect(status().isUnauthorized());
        mvc.perform(machine(report, UUID.randomUUID()))
                .andExpect(jsonPath("$.data.status").value("REJECTED"));
        mvc.perform(machine(report.deepCopy().put("preMs", 0.5), instance))
                .andExpect(status().isBadRequest());
        mvc.perform(machine(report.deepCopy().put("objectKey", "other"), instance))
                .andExpect(status().isBadRequest());
        mvc.perform(machine(report.deepCopy().put("schemaVersion", 1.0), instance))
                .andExpect(status().isBadRequest());
        mvc.perform(
                        machine(
                                report.deepCopy().put("sizeBytes", VideoEvidence.MAX_BYTES + 1),
                                instance))
                .andExpect(status().isBadRequest());
        assertThat(send(report.deepCopy().put("runId", UUID.randomUUID().toString())))
                .isEqualTo("REJECTED");
        assertThat(send(report.deepCopy().put("bindingId", "other"))).isEqualTo("REJECTED");
        jdbc.update("UPDATE algo_task_result SET result_kind='RECOGNITION'");
        assertThat(send(report)).isEqualTo("REJECTED");
        jdbc.update("UPDATE algo_task_result SET result_kind='ALARM'");
        jdbc.update("UPDATE algo_task_assignment SET accepted_at=DATEADD('SECOND',-9,stopped_at)");
        assertThat(send(report)).isEqualTo("REJECTED");
        jdbc.update("UPDATE algo_task_assignment SET accepted_at=NULL");
        jdbc.update("UPDATE algo_task_assignment SET stopped_at=DATEADD('SECOND',-2,stopped_at)");
        assertThat(send(report)).isEqualTo("REJECTED");
        jdbc.update(
                "UPDATE algo_task_assignment SET stopped_at=NULL,spec_sha256=?", "b".repeat(64));
        assertThat(send(report)).isEqualTo("REJECTED");
        String denied =
                jdbc.queryForObject(
                        "SELECT REPLACE(spec_text,'true','false') FROM algo_task_assignment WHERE id=508",
                        String.class);
        jdbc.update(
                "UPDATE algo_task_assignment SET spec_text=?,spec_sha256=? WHERE id=508",
                denied,
                S3Signature.hash(denied.getBytes(StandardCharsets.UTF_8)));
        assertThat(send(report)).isEqualTo("REJECTED");
        assertThat(store.requests()).isZero();
    }

    private String authorize(ObjectNode payload) throws Exception {
        return statusOf(machine(INGEST + "/authorize", payload, instance));
    }

    private String send(ObjectNode payload) throws Exception {
        return statusOf(machine(payload, instance));
    }

    private String statusOf(MockHttpServletRequestBuilder request) throws Exception {
        var body =
                mvc.perform(request)
                        .andExpect(status().isOk())
                        .andReturn()
                        .getResponse()
                        .getContentAsByteArray();
        return json.readTree(body).at("/data/status").asText();
    }

    private MockHttpServletRequestBuilder machine(JsonNode payload, UUID sender) {
        return machine(INGEST, payload, sender);
    }

    private MockHttpServletRequestBuilder machine(String uri, JsonNode payload, UUID sender) {
        return post(uri)
                .secure(true)
                .header("X-Node-Id", "edge")
                .header("Authorization", "Bearer video-integration-token-for-test-0001")
                .header("X-Agent-Instance", sender)
                .contentType("application/json")
                .content(payload.toString());
    }
}
