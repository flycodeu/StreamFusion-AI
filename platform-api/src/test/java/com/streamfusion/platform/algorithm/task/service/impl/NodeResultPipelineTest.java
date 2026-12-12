package com.streamfusion.platform.algorithm.task.service.impl;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import com.fasterxml.jackson.databind.JsonNode;
import com.streamfusion.platform.common.util.PlatformTime;
import com.streamfusion.platform.storage.s3.StorageNetwork;
import com.streamfusion.platform.support.CameraTestSupport;
import com.sun.net.httpserver.HttpServer;
import io.micrometer.core.instrument.MeterRegistry;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.net.*;
import java.nio.file.*;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import javax.imageio.ImageIO;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

@SpringBootTest(
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {
            "platform.auth.initial-password=Initial1!",
            "platform.camera.active-key-id=testkey",
            "platform.camera.keys.testkey=AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA=",
            "platform.camera.network-policies.test.name=Isolated test destinations",
            "platform.camera.network-policies.test.cidrs[0]=10.0.0.0/8",
            "server.ssl.enabled=false",
            "platform.algorithm.node-tokens.edge=fixture-machine-token-for-result-000001",
            "spring.datasource.url=jdbc:h2:mem:recognition_wire;MODE=MySQL;DB_CLOSE_DELAY=-1"
        })
class NodeResultPipelineTest extends CameraTestSupport {
    static final String TOKEN = "fixture-machine-token-for-result-000001";
    static final String BATCH = "/internal/algo/v2/events/batch";
    @MockitoBean StorageNetwork network;
    @MockitoBean ResultMediaLocations locations;
    @MockitoBean NodeStreamAccess streamAccess;
    @Autowired Clock clock;
    @Autowired MeterRegistry metrics;
    @LocalServerPort int port;
    @TempDir Path scratch;
    private final UUID instance = UUID.randomUUID(),
            run = UUID.randomUUID(),
            image = UUID.randomUUID();
    private String channel, specSha;
    private Csrf operator;
    private HttpServer objectStore;
    private String endpoint;
    private final Map<String, byte[]> objects = new ConcurrentHashMap<>();

    @org.springframework.test.context.DynamicPropertySource
    static void initializeIsolatedDb(
            org.springframework.test.context.DynamicPropertyRegistry registry) throws Exception {
        try (var connection =
                java.sql.DriverManager.getConnection(
                        "jdbc:h2:mem:recognition_wire;MODE=MySQL;DB_CLOSE_DELAY=-1", "sa", "")) {
            com.streamfusion.platform.support.IdentitySchema.initialize(connection);
        }
    }

    @BeforeEach
    void prepare() throws Exception {
        operator = admin();
        channel =
                camera(operator, source(operator).path("sourceId").asText(), "有权限的测试相机")
                        .path("cameraId")
                        .asText();
        var device = deviceOfChannel(channel);
        var now = PlatformTime.nowMicros(clock);
        var spec =
                json.createObjectNode()
                        .put("taskName", "烟火任务")
                        .put("runMode", "PRODUCTION")
                        .put("scheduleAnchor", clock.instant().minusSeconds(60).toString());
        spec.putObject("camera")
                .put("cameraName", "测试相机")
                .put("deviceId", device)
                .put("cameraId", channel);
        spec.set(
                "schedule",
                json.readTree(
                        "{\"mode\":\"CONTINUOUS\",\"shifts\":[],\"shutdowns\":[],\"times\":[]}"));
        spec.putArray("scenarios")
                .addObject()
                .put("taskScenarioId", "bind-fire")
                .put("scenarioName", "烟火检测")
                .put("scenarioCode", "fire_smoke")
                .putObject("evidence")
                .put(
                        "saveAnnotatedImage",
                        false); // Published before annotated evidence became mandatory.
        specSha = TaskDocuments.digest(spec.toString());
        jdbc.update(
                "INSERT INTO algo_node(node_id,instance_id,name,scenario_codes,last_heartbeat_at) VALUES('edge',?,'东厂二号','{}',?)",
                instance.toString(),
                now);
        jdbc.update(
                "INSERT INTO algo_task(id,camera_id,name,desired_state,actual_state,active_assignment_id,published_version,created_by,updated_by,updated_at) VALUES(603,?,'烟火','RUNNING','STARTING',604,1,1,1,?)",
                channel,
                now);
        jdbc.update(
                "INSERT INTO algo_task_version(task_id,task_version,camera_id,config_json,published_by,published_at) VALUES(603,1,?,'{}',1,?)",
                channel,
                now);
        jdbc.update(
                """
            INSERT INTO algo_task_assignment(id,task_id,task_version,epoch,node_id,node_name_snapshot,instance_id,spec_text,spec_sha256,state,accepted_at,lease_until)
            VALUES(604,603,1,1,'edge','东厂二号',?,?,?,'ACCEPTED',?,?)
            """,
                instance.toString(),
                spec.toString(),
                specSha,
                now.minusMinutes(2),
                now.plusMinutes(2));
        when(network.resolve(any(), anyString())).thenReturn(InetAddress.getLoopbackAddress());
        objectStore = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        objectStore.createContext(
                "/",
                exchange -> {
                    try (exchange) {
                        String key = exchange.getRequestURI().getPath();
                        if ("PUT".equals(exchange.getRequestMethod())) {
                            objects.put(key, exchange.getRequestBody().readAllBytes());
                            exchange.sendResponseHeaders(200, -1);
                            return;
                        }
                        byte[] bytes = objects.get(key);
                        if (bytes == null) {
                            exchange.sendResponseHeaders(404, -1);
                            return;
                        }
                        exchange.getResponseHeaders().set("ETag", "\"fixture\"");
                        exchange.getResponseHeaders()
                                .set("Last-Modified", "Mon, 07 Dec 2026 10:00:00 GMT");
                        exchange.getResponseHeaders().set("Content-Type", "image/jpeg");
                        if ("HEAD".equals(exchange.getRequestMethod())) {
                            exchange.getResponseHeaders()
                                    .set("Content-Length", Integer.toString(bytes.length));
                            exchange.sendResponseHeaders(200, -1);
                        } else {
                            exchange.sendResponseHeaders(200, bytes.length);
                            exchange.getResponseBody().write(bytes);
                        }
                    }
                });
        objectStore.start();
        endpoint = "http://127.0.0.1:" + objectStore.getAddress().getPort();
        long storage =
                write(
                                post("/storage/instances"),
                                operator,
                                Map.of(
                                        "name",
                                        "节点标注图",
                                        "endpoint",
                                        endpoint,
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
                                                        "annotated/")),
                                        "idempotencyKey",
                                        UUID.randomUUID().toString()),
                                201)
                        .path("instanceId")
                        .asLong();
        when(locations.nodes())
                .thenReturn(
                        Map.of(
                                "edge",
                                new ResultMediaLocations.Location(storage, "fixture-results")));
    }

    @AfterEach
    void stopFixture() {
        if (objectStore != null) objectStore.stop(0);
    }

    @Test
    void replaysAndLateEvidenceRemainOneResult() throws Exception {
        UUID id = UUID.randomUUID();
        // Both lease and event persist DATETIME(6), including a first frame near a rounding
        // boundary.
        String at =
                clock.instant()
                        .minusSeconds(1)
                        .truncatedTo(java.time.temporal.ChronoUnit.SECONDS)
                        .plusNanos(999_999_800)
                        .toString();
        var open =
                json.createObjectNode()
                        .put("operation", "OPEN")
                        .put("revision", 1)
                        .put("eventId", id.toString())
                        .put("assignmentId", "604")
                        .put("assignmentEpoch", 1)
                        .put("taskVersion", 1)
                        .put("taskId", "603")
                        .put("cameraId", channel)
                        .put("runId", run.toString())
                        .put("bindingId", "bind-fire")
                        .put("scenarioCode", "fire_smoke")
                        .put("reasonCode", "FIRE_DETECTED")
                        .put("subjectKey", "label:fire")
                        .put("observedAt", at)
                        .put("timeSource", "NODE_OBSERVED")
                        .put("confidence", 0.94)
                        .put("sourceWidth", 64)
                        .put("sourceHeight", 48)
                        .put("totalBoxCount", 0);
        open.putArray("boxes");
        open.put("resultKind", "RECOGNITION");
        open.putObject("evidence")
                .putObject("annotated")
                .put("state", "PENDING")
                .put("evidenceId", image.toString());
        assertThat(batch(instance, open.deepCopy()).at("/0/status").asText()).isEqualTo("REJECTED");
        var output = open.putObject("output").put("schemaVersion", 1);
        output.putObject("data").put("mark", "000731").putArray("values").add(12).add(34);
        var oversized = open.deepCopy();
        var values =
                oversized
                        .putObject("output")
                        .put("schemaVersion", 1)
                        .putObject("data")
                        .putArray("values");
        for (int i = 0; i < 65; i++) values.add(i);
        var mixed = batch(instance, oversized, open);
        assertThat(mixed.at("/0/status").asText()).isEqualTo("REJECTED");
        assertThat(mixed.at("/1/code").asText()).isEqualTo("RUN_RECEIPT_PENDING");
        var receipt =
                Map.of(
                        "state",
                        "RUNNING",
                        "assignmentEpoch",
                        1,
                        "sha256",
                        specSha,
                        "runId",
                        run,
                        "observedAt",
                        at);
        machine("/internal/algo/v1/assignments/604/versions/1/receipts", instance, receipt);

        var jpeg = new ByteArrayOutputStream();
        ImageIO.write(new BufferedImage(8, 8, BufferedImage.TYPE_INT_RGB), "jpg", jpeg);
        var update =
                json.createObjectNode()
                        .put("eventId", id.toString())
                        .put("revision", 2)
                        .put("operation", "EVIDENCE_UPDATE");
        update.putObject("evidence")
                .putObject("annotated")
                .put("state", "READY")
                .put("evidenceId", image.toString())
                .put("sizeBytes", jpeg.size())
                .put(
                        "sha256",
                        com.streamfusion.platform.storage.s3.S3Signature.hash(jpeg.toByteArray()));
        assertThat(batch(instance, update).at("/0/code").asText())
                .isEqualTo("PREVIOUS_REVISION_MISSING");
        var pool = Executors.newFixedThreadPool(2);
        try {
            var race =
                    pool.invokeAll(
                            List.<Callable<String>>of(
                                    () -> batch(instance, open).at("/0/status").asText(),
                                    () -> batch(instance, open).at("/0/status").asText()));
            assertThat(List.of(race.get(0).get(), race.get(1).get()))
                    .containsExactlyInAnyOrder("ACCEPTED", "DUPLICATE");
        } finally {
            pool.shutdownNow();
        }
        String path = "/algorithm/events/" + id;
        var before = read(path, operator);
        assertThat(before.path("annotatedState").asText()).isEqualTo("PENDING");
        assertThat(before.path("resultKind").asText()).isEqualTo("RECOGNITION");
        assertThat(before.path("output")).isEqualTo(output);
        var firstReceived =
                jdbc.queryForObject(
                        "SELECT received_at FROM algo_task_result WHERE event_id=?",
                        LocalDateTime.class,
                        id.toString());
        assertThat(Instant.parse(batch(instance, open).at("/0/receivedAt").asText()))
                .isEqualTo(PlatformTime.toInstant(firstReceived));
        when(network.resolve(any(), anyString()))
                .thenAnswer(
                        call -> {
                            Thread.sleep(2100);
                            return InetAddress.getLoopbackAddress();
                        })
                .thenReturn(InetAddress.getLoopbackAddress());
        var delayed = batch(instance, update, update, open);
        assertThat(delayed.at("/0/code").asText()).isEqualTo("IMAGE_NOT_READABLE");
        assertThat(delayed.at("/1/code").asText()).isEqualTo("IMAGE_CHECK_DEFERRED");
        assertThat(delayed.at("/2/status").asText()).isEqualTo("DUPLICATE");
        assertThat(
                        metrics.get("algorithm.result.receipt")
                                .tags("revision", "2", "status", "RETRY")
                                .timer()
                                .count())
                .isGreaterThanOrEqualTo(3);
        var newInstance = UUID.randomUUID();
        jdbc.update(
                "UPDATE algo_node SET instance_id=? WHERE node_id='edge'", newInstance.toString());
        objects.put("/fixture-results/annotated/" + image + ".jpg", jpeg.toByteArray());
        var statuses =
                batch(newInstance, open.deepCopy().put("confidence", 0.02), update, update, open);
        assertThat(statuses.findValuesAsText("status"))
                .containsExactly("CONFLICT", "ACCEPTED", "DUPLICATE", "DUPLICATE");
        var after = read(path, operator);
        assertThat(after.path("receivedAt")).isEqualTo(before.path("receivedAt"));
        assertThat(after.path("annotatedState").asText()).isEqualTo("READY");
        assertThat(after.path("output")).isEqualTo(output);
        mvc.perform(get(path + "/images/annotated").session(operator.session()))
                .andExpect(status().isOk())
                .andExpect(content().bytes(jpeg.toByteArray()));
        counts();
    }

    @Test
    void structuredChineseObjectKeyRoundTripsAndRejectsMismatch() throws Exception {
        UUID id = UUID.randomUUID();
        String at = clock.instant().minusSeconds(1).toString();
        String structuredKey =
                "annotated/烟火检测/烟火任务_T603/2026-12-10/103522_"
                        + image.toString().substring(0, 8)
                        + ".jpg";
        var receipt =
                Map.of(
                        "state",
                        "RUNNING",
                        "assignmentEpoch",
                        1,
                        "sha256",
                        specSha,
                        "runId",
                        run,
                        "observedAt",
                        at);
        machine("/internal/algo/v1/assignments/604/versions/1/receipts", instance, receipt);

        var badOpen =
                json.createObjectNode()
                        .put("operation", "OPEN")
                        .put("revision", 1)
                        .put("eventId", id.toString())
                        .put("assignmentId", "604")
                        .put("assignmentEpoch", 1)
                        .put("taskVersion", 1)
                        .put("taskId", "603")
                        .put("cameraId", channel)
                        .put("runId", run.toString())
                        .put("bindingId", "bind-fire")
                        .put("scenarioCode", "fire_smoke")
                        .put("reasonCode", "FIRE_DETECTED")
                        .put("subjectKey", "label:fire")
                        .put("observedAt", at)
                        .put("timeSource", "NODE_OBSERVED")
                        .put("confidence", 0.94)
                        .put("sourceWidth", 64)
                        .put("sourceHeight", 48)
                        .put("totalBoxCount", 0);
        badOpen.putArray("boxes");
        badOpen.putObject("evidence")
                .putObject("annotated")
                .put("state", "PENDING")
                .put("evidenceId", image.toString())
                .put(
                        "objectKey",
                        "annotated/../escape_" + image.toString().substring(0, 8) + ".jpg");
        assertThat(batch(instance, badOpen).at("/0/status").asText()).isEqualTo("REJECTED");

        var open = badOpen.deepCopy();
        ((com.fasterxml.jackson.databind.node.ObjectNode) open.at("/evidence/annotated"))
                .put("objectKey", structuredKey);
        assertThat(batch(instance, open).at("/0/status").asText()).isEqualTo("ACCEPTED");
        jdbc.update(
                "UPDATE algo_task_result SET received_at=? WHERE event_id=?",
                PlatformTime.nowMicros(clock).minusHours(73),
                id.toString());
        assertThat(read("/algorithm/events/" + id, operator).path("annotatedState").asText())
                .isEqualTo("EXPIRED");
        mvc.perform(
                        get("/algorithm/events/" + id + "/images/annotated")
                                .session(operator.session()))
                .andExpect(status().isGone());

        var jpeg = new ByteArrayOutputStream();
        ImageIO.write(new BufferedImage(8, 8, BufferedImage.TYPE_INT_RGB), "jpg", jpeg);
        String sha = com.streamfusion.platform.storage.s3.S3Signature.hash(jpeg.toByteArray());
        objects.put("/fixture-results/" + structuredKey, jpeg.toByteArray());

        var mismatchUpdate =
                json.createObjectNode()
                        .put("eventId", id.toString())
                        .put("revision", 2)
                        .put("operation", "EVIDENCE_UPDATE");
        mismatchUpdate
                .putObject("evidence")
                .putObject("annotated")
                .put("state", "READY")
                .put("evidenceId", image.toString())
                .put("sizeBytes", jpeg.size())
                .put("sha256", sha)
                .put(
                        "objectKey",
                        "annotated/烟火检测/另一任务_T603/2026-12-10/103522_"
                                + image.toString().substring(0, 8)
                                + ".jpg");
        assertThat(batch(instance, mismatchUpdate).at("/0/status").asText()).isEqualTo("CONFLICT");

        var update = mismatchUpdate.deepCopy();
        ((com.fasterxml.jackson.databind.node.ObjectNode) update.at("/evidence/annotated"))
                .put("objectKey", structuredKey);
        assertThat(batch(instance, update).at("/0/status").asText()).isEqualTo("ACCEPTED");

        assertThat(
                        jdbc.queryForObject(
                                "SELECT object_key FROM algo_task_result WHERE event_id=?",
                                String.class,
                                id.toString()))
                .isEqualTo(structuredKey);
        mvc.perform(
                        get("/algorithm/events/" + id + "/images/annotated")
                                .session(operator.session()))
                .andExpect(status().isOk())
                .andExpect(content().bytes(jpeg.toByteArray()));
        counts();
    }

    @Test
    @EnabledIfEnvironmentVariable(named = "SF_RESULT_AGENT_PYTHON", matches = ".+")
    void realPythonReporterThroughHttp() throws Exception {
        runPythonReporter();
        var received = json.readTree(scratch.resolve("receipt.json").toFile());
        String path = "/algorithm/events/" + received.path("eventId").asText();
        var detail = read(path, operator);
        assertThat(detail.path("annotatedState").asText()).isEqualTo("READY");
        assertThat(detail.path("resultKind").asText()).isEqualTo("RECOGNITION");
        assertThat(detail.path("output"))
                .isEqualTo(
                        json.readTree(
                                """
                {"schemaVersion":1,"data":{"mark":"000731","segments":["A07","002"],"values":[12,34]}}
                """));
        mvc.perform(get(path + "/images/annotated").session(operator.session()))
                .andExpect(status().isOk())
                .andExpect(content().bytes(Files.readAllBytes(scratch.resolve("result.jpg"))));
        assertThat(jdbc.queryForObject("SELECT count(*) FROM algo_task_result", Integer.class))
                .isOne();
        assertThat(
                        jdbc.queryForObject(
                                "SELECT count(*) FROM algo_task_result_receipt", Integer.class))
                .isEqualTo(3);
    }

    @Test
    @EnabledIfEnvironmentVariable(named = "SF_RESULT_AGENT_PYTHON", matches = ".+")
    @EnabledIfEnvironmentVariable(
            named = "SF_RESULT_RTSP_URL",
            matches = "rtsp://127\\.0\\.0\\.1:.+")
    void taskSyncProducesVehicleResultFromRtspThroughRealRuntime() throws Exception {
        var spec =
                (com.fasterxml.jackson.databind.node.ObjectNode)
                        json.readTree(
                                Files.readString(
                                        Path.of(
                                                "../contracts/examples/task-spec-v2.2.example.json")));
        spec.put("taskId", "603")
                .put("assignmentId", "604")
                .put("taskVersion", 1)
                .put("taskName", "车辆识别验收")
                .put("runMode", "PRODUCTION");
        spec.withObject("/camera")
                .put("cameraId", channel)
                .put("deviceId", deviceOfChannel(channel));
        spec.withObject("/schedule").put("mode", "CONTINUOUS");
        spec.withObject("/runtime/preview").put("annotatedMode", "OFF");
        var scene = (com.fasterxml.jackson.databind.node.ObjectNode) spec.at("/scenarios/0");
        scene.put("scenarioCode", "vehicle_recognition").put("scenarioName", "车辆识别");
        scene.withObject("/params").put("holdSeconds", 0);
        scene.withObject("/evidence").put("saveAnnotatedImage", true);
        specSha = TaskDocuments.digest(spec.toString());
        jdbc.update(
                "UPDATE algo_task_assignment SET spec_text=?,spec_sha256=? WHERE id=604",
                spec.toString(),
                specSha);
        when(streamAccess.resolve("edge", instance, 604L, 1L))
                .thenReturn(
                        new com.streamfusion.platform.algorithm.task.pojo.vo.NodeStreamVo(
                                System.getenv("SF_RESULT_RTSP_URL")));

        runPythonReporter("--live");
        var received = json.readTree(scratch.resolve("receipt.json").toFile());
        String path = "/algorithm/events/" + received.path("eventId").asText();
        var detail = read(path, operator);
        assertThat(detail.path("resultKind").asText()).isEqualTo("RECOGNITION");
        assertThat(detail.at("/output/data/vehicleType").asText()).isEqualTo("car");
        assertThat(detail.path("annotatedState").asText()).isEqualTo("READY");
        assertThat(detail.path("runId").asText()).isEqualTo(received.path("runId").asText());
        counts();
    }

    private void runPythonReporter(String... mode) throws Exception {
        Path repo = Path.of("..").toRealPath();
        var command =
                new ArrayList<>(
                        List.of(
                                System.getenv("SF_RESULT_AGENT_PYTHON"),
                                repo.resolve("scripts/tests/recognition-wire-node.py").toString(),
                                "http://127.0.0.1:" + port,
                                instance.toString(),
                                channel,
                                run.toString(),
                                scratch.toString()));
        command.addAll(List.of(mode));
        var pb = new ProcessBuilder(command);
        pb.directory(repo.resolve("algorithm-node/node-agent").toFile());
        pb.environment().put("SF_FIXTURE_SPEC_SHA256", specSha);
        pb.environment().put("SF_FIXTURE_S3_URL", endpoint);
        pb.environment().put("PYTHONPATH", pb.directory().toString());
        pb.environment().put("PYTHONUTF8", "1");
        var output = scratch.resolve("wire.log");
        var child = pb.redirectErrorStream(true).redirectOutput(output.toFile()).start();
        try {
            assertThat(child.waitFor(90, TimeUnit.SECONDS)).isTrue();
            assertThat(child.exitValue()).as(Files.readString(output)).isZero();
        } finally {
            if (child.isAlive()) child.destroyForcibly();
        }
    }

    private JsonNode batch(UUID sender, JsonNode... items) throws Exception {
        return machine(BATCH, sender, Map.of("schemaVersion", "2.0", "items", List.of(items)))
                .path("items");
    }

    private JsonNode machine(String url, UUID sender, Object body) throws Exception {
        var response =
                mvc.perform(
                                post(url)
                                        .secure(true)
                                        .header("X-Node-Id", "edge")
                                        .header("Authorization", "Bearer " + TOKEN)
                                        .header("X-Agent-Instance", sender)
                                        .contentType("application/json")
                                        .content(json.writeValueAsBytes(body)))
                        .andExpect(status().isOk())
                        .andReturn()
                        .getResponse();
        return json.readTree(response.getContentAsByteArray()).path("data");
    }

    private void counts() {
        assertThat(jdbc.queryForObject("SELECT count(*) FROM algo_task_result", Integer.class))
                .isOne();
        assertThat(
                        jdbc.queryForObject(
                                "SELECT count(*) FROM algo_task_result_receipt", Integer.class))
                .isEqualTo(2);
    }
}
