package com.streamfusion.platform;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;

import com.streamfusion.platform.support.CameraTestSupport;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;

class CameraDeviceCreationIntegrationTest extends CameraTestSupport {
    @Test
    void directCameraListAndEditorPreferTheSameNameOverTheReportedModel() throws Exception {
        var actor = admin();
        var response =
                write(
                        post("/camera-devices"),
                        actor,
                        Map.of(
                                "clientRequestId",
                                requestId(),
                                "localName",
                                "码头-209",
                                "firstChannel",
                                Map.of(
                                        "name",
                                        "码头-209",
                                        "connection",
                                        Map.of("host", "192.0.2.209"))),
                        201);
        var id = response.path("deviceId").asText();
        jdbc.update(
                "UPDATE camera_device SET local_name=NULL, source_name='DH-model', model='DH-model' WHERE id=?",
                id);
        for (String name : List.of("码头-209", "码头入口")) {
            assertThat(read("/camera-devices/" + id, actor).path("name").asText()).isEqualTo(name);
            var row = read("/camera-devices/page", actor).path("items").get(0);
            assertThat(row.path("name").asText()).isEqualTo(name);
            assertThat(row.path("model").asText()).isEqualTo("DH-model");
            if (name.equals("码头-209"))
                jdbc.update("UPDATE camera_device SET local_name='码头入口' WHERE id=?", id);
        }
    }

    @Test
    void offlineRegistrationPersistsTheEnteredVideoPortAndRejectsInvalidPorts() throws Exception {
        var actor = admin();
        var connection = new LinkedHashMap<String, Object>();
        connection.put("host", "192.0.2.41");
        connection.put("rtspPort", 65536);
        var device =
                Map.of(
                        "clientRequestId",
                        requestId(),
                        "localName",
                        "北门",
                        "firstChannel",
                        Map.of("name", "北门", "connection", connection));
        write(post("/camera-devices"), actor, device, 400);
        connection.put("rtspPort", 8554);
        write(post("/camera-devices"), actor, device, 201);
        assertThat(jdbc.queryForObject("SELECT rtsp_port FROM camera_source", Integer.class))
                .isEqualTo(8554);
    }

    @Test
    void countsTwoDevicesAndSeventeenChannelsAcrossOverlappingGroups() throws Exception {
        var auth = admin();
        String sourceId = source(auth).path("sourceId").asText();
        String root =
                write(post("/camera-groups"), auth, Map.of("name", "厂区"), 201)
                        .path("groupId")
                        .asText();
        String child =
                write(post("/camera-groups"), auth, Map.of("name", "巡检", "parentId", root), 201)
                        .path("groupId")
                        .asText();
        String recorder =
                write(
                                post("/camera-devices"),
                                auth,
                                Map.of(
                                        "clientRequestId",
                                        requestId(),
                                        "localName",
                                        "北门录像机",
                                        "deviceType",
                                        "NVR"),
                                201)
                        .path("deviceId")
                        .asText();
        var version = "0";
        for (int index = 1; index <= 16; index++) {
            var body = new LinkedHashMap<>(cameraBody(sourceId, "北门画面 " + index, requestId()));
            body.put("deviceVersion", version);
            version =
                    write(post("/camera-devices/" + recorder + "/channels"), auth, body, 201)
                            .path("deviceVersion")
                            .asText();
        }
        assignGroups(auth, recorder, version, List.of(root, child));
        var standalone = camera(auth, sourceId, "独立相机");
        String ipc = standalone.path("deviceId").asText();
        assignGroups(auth, ipc, "0", List.of(child));

        String pagePath = "/camera-devices/page?size=1&includeDescendants=true&groupId=" + root;
        var first = read(pagePath, auth);
        var second = read(pagePath + "&page=2", auth);
        assertThat(first.path("total").asInt()).isEqualTo(2);
        assertThat(second.path("total").asInt()).isEqualTo(2);
        assertThat(
                        List.of(
                                first.path("items").get(0).path("deviceId").asText(),
                                second.path("items").get(0).path("deviceId").asText()))
                .containsExactlyInAnyOrder(recorder, ipc);
        assertThat(read("/camera-groups/" + root, auth).path("visibleDeviceCount").asInt())
                .isEqualTo(2);
        var matched = read("/camera-devices/page?name=北门画面 16", auth);
        assertThat(matched.path("total").asInt()).isOne();
        assertThat(matched.path("items").get(0).path("channelCount").asInt()).isEqualTo(16);
        var rows = read("/camera-devices/" + recorder + "/channels", auth);
        assertThat(rows.path("total").asInt()).isEqualTo(16);
        assertThat(rows.path("items").get(0).path("channelId").asText()).isNotBlank();
        assertThat(read("/camera-devices/" + ipc + "/channels", auth).path("total").asInt())
                .isOne();
    }

    @Test
    void concurrentCreateReplaysTheSameDeviceChannelAndProfile() throws Exception {
        var auth = admin();
        String sourceId = source(auth).path("sourceId").asText();
        var first = new LinkedHashMap<>(cameraBody(sourceId, "首路", requestId()));
        first.remove("clientRequestId");
        String request = requestId();
        var body = Map.of("clientRequestId", request, "localName", "并发设备", "firstChannel", first);
        var ready = new CountDownLatch(2);
        var start = new CountDownLatch(1);
        try (var workers = Executors.newVirtualThreadPerTaskExecutor()) {
            java.util.concurrent.Callable<com.fasterxml.jackson.databind.JsonNode> submit =
                    () -> {
                        ready.countDown();
                        assertThat(start.await(10, TimeUnit.SECONDS)).isTrue();
                        return write(post("/camera-devices"), auth, body, 201);
                    };
            var one = workers.submit(submit);
            var two = workers.submit(submit);
            assertThat(ready.await(10, TimeUnit.SECONDS)).isTrue();
            start.countDown();
            assertThat(one.get(15, TimeUnit.SECONDS)).isEqualTo(two.get(15, TimeUnit.SECONDS));
        }
        for (String table : List.of("camera_device", "camera_channel"))
            assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM " + table, Long.class)).isOne();
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM camera_stream_profile", Long.class))
                .isEqualTo(2);
        assertThat(
                        jdbc.queryForObject(
                                "SELECT COUNT(*) FROM camera_create_request WHERE client_request_id=?",
                                Long.class,
                                request))
                .isOne();
    }

    private void assignGroups(Csrf auth, String id, String version, List<String> groups)
            throws Exception {
        String path = "/camera-devices/" + id + "/groups";
        var preview =
                write(
                        post(path + "/preview"),
                        auth,
                        Map.of("version", version, "groupIds", groups),
                        200);
        write(
                put(path),
                auth,
                Map.of(
                        "version",
                        version,
                        "groupIds",
                        groups,
                        "confirmation",
                        preview.path("confirmation").asText()),
                200);
    }

    @Test
    void addsTwoChannelsToAnEmptyDeviceAndReplaysWithoutCreatingAnother() throws Exception {
        var auth = admin();
        var deviceBody =
                Map.of("clientRequestId", requestId(), "localName", "北门录像机", "deviceType", "NVR");
        var device = write(post("/camera-devices"), auth, deviceBody, 201);
        String deviceId = device.path("deviceId").asText();
        assertThat(device.path("channelCount").asInt()).isZero();
        var emptyPage = read("/camera-devices/page", auth);
        assertThat(emptyPage.path("total").asInt()).isOne();
        assertThat(emptyPage.path("items").get(0).path("channelCount").asInt()).isZero();
        assertThat(read("/camera-devices/" + deviceId, auth).path("name").asText())
                .isEqualTo("北门录像机");
        assertThat(write(post("/camera-devices"), auth, deviceBody, 201)).isEqualTo(device);

        String sourceId = source(auth).path("sourceId").asText();
        var channelPath = "/camera-devices/" + deviceId + "/channels";
        var first = new LinkedHashMap<>(cameraBody(sourceId, "东门", requestId()));
        first.put("deviceVersion", "0");
        var created = write(post(channelPath), auth, first, 201);
        assertThat(created.path("deviceId").asText()).isEqualTo(deviceId);
        assertThat(created.path("deviceVersion").asText()).isEqualTo("1");
        assertThat(created.path("channelId").asText()).isNotBlank();
        assertThat(write(post(channelPath), auth, first, 201)).isEqualTo(created);

        String secondSourceId = source(auth).path("sourceId").asText();
        var second = new LinkedHashMap<>(cameraBody(secondSourceId, "西门", requestId()));
        second.put("deviceVersion", "0");
        write(post(channelPath), auth, second, 409);
        second.put("deviceVersion", "1");
        var added = write(post(channelPath), auth, second, 201);
        assertThat(added.path("channelId").asText())
                .isNotEqualTo(created.path("channelId").asText());
        assertThat(read("/camera-devices/" + deviceId, auth).path("version").asText())
                .isEqualTo("2");
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM camera_device", Long.class))
                .isEqualTo(1);
        assertThat(
                        jdbc.queryForObject(
                                "SELECT COUNT(*) FROM camera_channel WHERE device_id=?",
                                Long.class,
                                deviceId))
                .isEqualTo(2);
        var page = read("/camera-devices/page?size=1", auth);
        assertThat(page.path("total").asInt()).isOne();
        assertThat(page.path("items").get(0).path("deviceId").asText()).isEqualTo(deviceId);
        assertThat(page.path("items").get(0).path("channelCount").asInt()).isEqualTo(2);
        var filtered = read("/camera-devices/page?name=西门", auth);
        assertThat(filtered.path("total").asInt()).isOne();
        assertThat(filtered.path("items").get(0).path("channelCount").asInt()).isEqualTo(2);
    }

    @Test
    void rollsBackDeviceAndReceiptWhenFirstChannelSourceDoesNotExist() throws Exception {
        var auth = admin();
        var first = new LinkedHashMap<>(cameraBody("900", "首路", requestId()));
        first.remove("clientRequestId");
        String key = requestId();
        var command =
                Map.of(
                        "clientRequestId",
                        key,
                        "localName",
                        "首路设备",
                        "deviceType",
                        "IPC",
                        "firstChannel",
                        first);

        write(post("/camera-devices"), auth, command, 404);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM camera_device", Long.class)).isZero();
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM camera_channel", Long.class)).isZero();
        assertThat(
                        jdbc.queryForObject(
                                "SELECT COUNT(*) FROM camera_create_request WHERE client_request_id=?",
                                Long.class,
                                key))
                .isZero();
        assertThat(
                        jdbc.queryForObject(
                                "SELECT COUNT(*) FROM sys_operation_log WHERE action='CAMERA_DEVICE_CREATE'",
                                Long.class))
                .isZero();

        first.put("sourceId", source(auth).path("sourceId").asText());
        var created = write(post("/camera-devices"), auth, command, 201);
        assertThat(created.path("channelCount").asInt()).isOne();
        assertThat(created.path("firstChannel").path("channelId").asText()).isNotBlank();
        assertThat(write(post("/camera-devices"), auth, command, 201)).isEqualTo(created);
    }
}
