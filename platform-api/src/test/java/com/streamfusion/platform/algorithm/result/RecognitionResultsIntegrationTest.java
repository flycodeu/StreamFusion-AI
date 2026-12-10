package com.streamfusion.platform.algorithm.result;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import com.fasterxml.jackson.databind.JsonNode;
import com.streamfusion.platform.common.util.PlatformTime;
import com.streamfusion.platform.storage.s3.S3Signature;
import com.streamfusion.platform.storage.s3.StorageNetwork;
import com.streamfusion.platform.support.CameraTestSupport;
import com.sun.net.httpserver.HttpServer;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.time.Clock;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import javax.imageio.ImageIO;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

/** Uses login sessions, current menu and camera grants, real SQL and a signed HTTP JPEG read. */
class RecognitionResultsIntegrationTest extends CameraTestSupport {
    @MockitoBean StorageNetwork network;
    @Autowired Clock clock;
    private final String sourceInstance = UUID.randomUUID().toString();
    private static final String API = "/algorithm/events";

    @Test
    void groupUnionDatePagingAndImageReadRespectLiveCameraGrants() throws Exception {
        var admin = admin();
        String source = source(admin).path("sourceId").asText();
        String groupA = group(admin, "左厂区", null);
        String childA = group(admin, "左厂区下属", groupA);
        String groupB = group(admin, "右厂区", null);
        String cameraA = channel(admin, source, childA, "左一");
        String cameraB = channel(admin, source, groupB, "右一");
        channel(admin, source, childA, "有权限但未配置任务");
        group(admin, "空分组", groupA);
        long aa = assignment(707, cameraA), ab = assignment(708, cameraB);

        var today = LocalDate.now(clock.withZone(PlatformTime.ZONE));
        var start = today.minusDays(6).atStartOfDay();
        String eventA = result(aa, start, "左一");
        String eventB = result(ab, start, "右一");
        for (int n = 1; n <= 21; n++) result(aa, start.plusSeconds(n), "左一");
        result(aa, start.minusNanos(1000), "早期");
        result(aa, today.plusDays(1).atStartOfDay(), "明天");

        jdbc.update("INSERT INTO sys_role(id,code,name) VALUES(8806,'RESULT_READER','结果查看')");
        jdbc.update(
                "INSERT INTO sys_role_menu(role_id,menu_id) SELECT 8806,id FROM sys_menu WHERE module_key='algorithm_result'");
        var alice = account(admin, "ResultLeft", groupA);
        var bob = account(admin, "ResultRight", groupB);
        var nobody = account(admin, "ResultNoGrant", null);
        assertThat(search(nobody, Map.of()).path("total").asLong()).isZero();
        assertThat(read(API + "/filter-options?kind=GROUP", nobody).path("items")).isEmpty();
        var groups = read(API + "/filter-options?kind=GROUP", alice).path("items");
        assertThat(values(groups, "id")).containsExactlyInAnyOrder(groupA, childA);
        var channels =
                read(API + "/filter-options?kind=CAMERA&parentId=" + childA, alice).path("items");
        assertThat(values(channels, "id")).containsExactly(cameraA);
        assertThat(
                        read(API + "/filter-options?kind=CAMERA&parentId=" + groupB, alice)
                                .path("total")
                                .asInt())
                .isZero();
        assertThat(read(API + "/filter-options?kind=TASK", alice).path("items")).hasSize(1);
        assertThat(read(API + "/filter-options?kind=NODE", bob).path("items")).hasSize(1);
        assertThat(read(API + "/filter-options?kind=REASON", alice).path("items")).hasSize(1);

        var filters =
                Map.of(
                        "scopeMode",
                        "SELECTED",
                        "groupIds",
                        List.of(groupA, childA, groupB),
                        "cameraIds",
                        List.of(cameraA, cameraB));
        var first = search(alice, filters);
        assertThat(first.path("total").asInt()).isEqualTo(22);
        assertThat(first.path("size").asInt()).isEqualTo(20);
        assertThat(first.path("items")).hasSize(20);
        var next = new java.util.HashMap<String, Object>(filters);
        next.put("page", 2);
        var second = search(alice, next);
        assertThat(second.path("items")).hasSize(2);
        assertThat(values(first.path("items"), "eventId"))
                .doesNotContainAnyElementsOf(values(second.path("items"), "eventId"));
        assertThat(values(second.path("items"), "eventId")).contains(eventA);
        assertThat(search(bob, filters).path("total").asInt()).isOne();
        assertThat(search(admin, filters).path("total").asInt()).isEqualTo(23);
        assertThat(
                        search(alice, Map.of("scopeMode", "SELECTED", "groupIds", List.of(groupB)))
                                .path("total")
                                .asInt())
                .isZero();
        assertThat(search(alice, Map.of("scopeMode", "SELECTED")).path("total").asInt()).isZero();
        write(post(API + "/search"), alice, Map.of("dateFrom", today.toString()), 400);
        assertThat(read(API + "/" + eventA, alice).path("sourceNodeId").asText())
                .isEqualTo("fixture-707");
        hidden(API + "/" + eventA, bob);
        hidden(API + "/" + eventB, alice);
        mvc.perform(get("/algorithm/results").session(alice.session()))
                .andExpect(status().isForbidden());
        jdbc.update("INSERT INTO sys_role(id,code,name) VALUES(8807,'TASK_READER','任务查看')");
        jdbc.update(
                "INSERT INTO sys_role_menu(role_id,menu_id) SELECT 8807,id FROM sys_menu WHERE module_key IN ('algorithm_task', 'camera')");
        var taskReader = account(admin, "TaskLeft", groupA, 8807);
        var taskOutsider = account(admin, "TaskRight", groupB, 8807);

        var imageId = UUID.randomUUID().toString();
        var path = API + "/" + eventA + "/images/annotated";
        var taskImagePath = "/algorithm/results/" + eventA + "/images/annotated";
        var jpeg = image();
        var calls = new AtomicInteger();
        when(network.resolve(any(), anyString())).thenReturn(InetAddress.getLoopbackAddress());
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext(
                "/fixture-results/annotated/" + imageId + ".jpg",
                ex -> {
                    calls.incrementAndGet();
                    ex.getResponseHeaders().set("ETag", "\"fixture-etag\"");
                    ex.getResponseHeaders().set("Last-Modified", "Mon, 07 Dec 2026 10:00:00 GMT");
                    ex.getResponseHeaders().set("Content-Type", "image/jpeg");
                    if (ex.getRequestMethod().equals("HEAD")) {
                        ex.getResponseHeaders()
                                .set("Content-Length", Integer.toString(jpeg.length));
                        ex.sendResponseHeaders(200, -1);
                    } else {
                        ex.sendResponseHeaders(200, jpeg.length);
                        ex.getResponseBody().write(jpeg);
                    }
                    ex.close();
                });
        server.start();
        try {
            var store =
                    write(
                                    post("/storage/instances"),
                                    admin,
                                    Map.of(
                                            "name",
                                            "识别结果隔离存储",
                                            "endpoint",
                                            "http://127.0.0.1:" + server.getAddress().getPort(),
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
            jdbc.update(
                    """
              UPDATE algo_task_result SET annotated_state='READY',evidence_ref=?,storage_instance_id=?,bucket=?,
                 object_key=?,image_size_bytes=?,image_sha256=? WHERE event_id=?
              """,
                    imageId,
                    store,
                    "fixture-results",
                    "annotated/" + imageId + ".jpg",
                    jpeg.length,
                    S3Signature.hash(jpeg),
                    eventA);
            var displayed = read(API + "/" + eventA, alice);
            assertThat(displayed.path("annotatedImageUrl").asText()).isEqualTo("/api" + path);
            mvc.perform(get(path).session(alice.session()))
                    .andExpect(status().isOk())
                    .andExpect(content().contentType("image/jpeg"))
                    .andExpect(content().bytes(jpeg))
                    .andExpect(header().string("Cache-Control", "no-store"));
            hidden(path, bob);
            assertThat(calls.get()).isEqualTo(2);
            var taskResult =
                    read("/algorithm/results?taskId=707&size=100", taskReader)
                            .path("items")
                            .valueStream()
                            .filter(row -> row.path("eventId").asText().equals(eventA))
                            .findFirst()
                            .orElseThrow();
            assertThat(taskResult.path("reasonCode")).isEqualTo(displayed.path("reasonCode"));
            assertThat(taskResult.path("confidence")).isEqualTo(displayed.path("confidence"));
            assertThat(taskResult.path("annotatedImageUrl").asText())
                    .isEqualTo("/api" + taskImagePath);
            mvc.perform(get(taskImagePath).session(taskReader.session()))
                    .andExpect(status().isOk())
                    .andExpect(content().bytes(jpeg));
            hidden(taskImagePath, taskOutsider);
            mvc.perform(get(taskImagePath).session(alice.session()))
                    .andExpect(status().isForbidden());
            assertThat(calls.get()).isEqualTo(4);
            jdbc.update(
                    "UPDATE algo_task_result SET image_sha256=? WHERE event_id=?",
                    "0".repeat(64),
                    eventA);
            mvc.perform(get(path).session(alice.session())).andExpect(status().isConflict());
            jdbc.update(
                    "UPDATE algo_task_result SET annotated_state='EXPIRED' WHERE event_id=?",
                    eventA);
            mvc.perform(get(path).session(alice.session())).andExpect(status().isGone());
            int beforeRevoke = calls.get();
            jdbc.update("DELETE FROM camera_user_group_grant WHERE group_id=?", groupA);
            assertThat(search(alice, filters).path("total").asInt()).isZero();
            hidden(path, alice);
            hidden(taskImagePath, taskReader);
            hidden(API + "/" + eventA, alice);
            assertThat(calls.get()).isEqualTo(beforeRevoke);
            // Moving a device changes the current tree and visibility, while the observed path
            // stays frozen.
            jdbc.update(
                    "UPDATE algo_task_result SET group_path_json=? WHERE event_id=?",
                    json.writeValueAsString(List.of(groupA, childA)),
                    eventA);
            setChannelPlacement(cameraA, groupB, "ENABLED");
            var moved = search(bob, Map.of("scopeMode", "SELECTED", "groupIds", List.of(groupB)));
            assertThat(moved.path("total").asInt()).isEqualTo(23);
            assertThat(read(API + "/" + eventA, bob).path("groupPath").get(1).asText())
                    .isEqualTo(childA);
            // A device grant is independent of the old and new group.
            long aliceId =
                    jdbc.queryForObject(
                            "SELECT id FROM sys_user WHERE username='ResultLeft'", Long.class);
            jdbc.update(
                    "INSERT INTO camera_user_device_grant(user_id,device_id,created_at) VALUES(?,?,CURRENT_TIMESTAMP)",
                    aliceId,
                    deviceOfChannel(cameraA));
            assertThat(
                            search(
                                            alice,
                                            Map.of(
                                                    "scopeMode",
                                                    "SELECTED",
                                                    "cameraIds",
                                                    List.of(cameraA)))
                                    .path("total")
                                    .asInt())
                    .isEqualTo(22);
        } finally {
            server.stop(0);
        }
    }

    private static byte[] image() throws Exception {
        var buffer = new ByteArrayOutputStream();
        ImageIO.write(new BufferedImage(16, 16, BufferedImage.TYPE_INT_RGB), "JPEG", buffer);
        return buffer.toByteArray();
    }

    private static Set<String> values(JsonNode array, String field) {
        var values = new HashSet<String>();
        array.forEach(item -> values.add(item.path(field).asText()));
        return values;
    }

    private JsonNode search(Csrf auth, Object filter) throws Exception {
        return write(post(API + "/search"), auth, filter, 200);
    }

    private void hidden(String path, Csrf auth) throws Exception {
        mvc.perform(get(path).session(auth.session())).andExpect(status().isNotFound());
    }

    private Csrf account(Csrf admin, String name, String group) throws Exception {
        return account(admin, name, group, 8806);
    }

    private Csrf account(Csrf admin, String name, String group, long role) throws Exception {
        long id = write(post("/user"), admin, Map.of("username", name), 201).path("id").asLong();
        jdbc.update("UPDATE sys_user SET status=1,must_change_password=FALSE WHERE id=?", id);
        jdbc.update("INSERT INTO sys_user_role(user_id,role_id) VALUES(?,?)", id, role);
        if (group != null)
            write(
                    put("/camera-scopes/users/" + id),
                    admin,
                    Map.of("version", "0", "groupIds", List.of(group), "deviceIds", List.of()),
                    200);
        return login(name, "Initial1!");
    }

    private String group(Csrf admin, String name, String parent) throws Exception {
        return write(
                        post("/camera-groups"),
                        admin,
                        parent == null
                                ? Map.of("name", name)
                                : Map.of("name", name, "parentId", parent),
                        201)
                .path("groupId")
                .asText();
    }

    private String channel(Csrf admin, String source, String group, String name) throws Exception {
        var id = camera(admin, source, name).path("cameraId").asText();
        setChannelPlacement(id, group, "ENABLED");
        return id;
    }

    private long assignment(long id, String camera) {
        jdbc.update(
                "INSERT INTO algo_task(id,camera_id,name,desired_state,actual_state,created_by,updated_by,updated_at) VALUES(?,?,'巡检','RUNNING','RUNNING',1,1,CURRENT_TIMESTAMP)",
                id,
                camera);
        jdbc.update(
                "INSERT INTO algo_task_version(task_id,task_version,camera_id,config_json,published_by,published_at) VALUES(?,1,?,'{}',1,CURRENT_TIMESTAMP)",
                id,
                camera);
        jdbc.update(
                "INSERT INTO algo_task_assignment(id,task_id,task_version,epoch,node_id,instance_id,spec_text,spec_sha256,state) VALUES(?,?,1,1,?,?,'{}',?,'RUNNING')",
                id,
                id,
                "fixture-" + id,
                sourceInstance,
                "0".repeat(64));
        return id;
    }

    private String result(long assignment, LocalDateTime time, String name) {
        var id = UUID.randomUUID().toString();
        jdbc.update(
                """
          INSERT INTO algo_task_result(event_id,assignment_id,task_version,binding_id,task_name,camera_name,
            scenario_name,scenario_code,reason_code,run_mode,observed_at)
          VALUES(?,?,1,'scene','测试任务',?,'火焰','fire_detect','FIRE_DETECTED','PRODUCTION',?)
          """,
                id,
                assignment,
                name,
                time);
        jdbc.update(
                """
                UPDATE algo_task_result SET task_id=?, camera_id=(SELECT camera_id FROM algo_task_version WHERE task_id=? AND task_version=1),
                    source_node_id=?,source_instance_id=? WHERE event_id=?
                """,
                assignment,
                assignment,
                "fixture-" + assignment,
                sourceInstance,
                id);
        return id;
    }
}
