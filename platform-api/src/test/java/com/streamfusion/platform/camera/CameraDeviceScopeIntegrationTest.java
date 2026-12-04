package com.streamfusion.platform.camera;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.JsonNode;
import com.streamfusion.platform.support.CameraTestSupport;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;

/** Device grants remain independent of stream identities and preserve the pending boundary. */
class CameraDeviceScopeIntegrationTest extends CameraTestSupport {
    @Test
    void concurrentScopeWritesAtTheSameVersionCommitExactlyOneSet() throws Exception {
        var auth = admin();
        var fixture = fixture(auth);
        String user = user(auth, "ConcurrentScopeViewer");
        var ready = new CountDownLatch(2);
        var start = new CountDownLatch(1);
        try (var workers = Executors.newVirtualThreadPerTaskExecutor()) {
            var left =
                    workers.submit(() -> saveScopeStatus(auth, user, fixture.left(), ready, start));
            var right =
                    workers.submit(
                            () -> saveScopeStatus(auth, user, fixture.right(), ready, start));
            assertThat(ready.await(10, TimeUnit.SECONDS)).isTrue();
            start.countDown();
            assertThat(List.of(left.get(15, TimeUnit.SECONDS), right.get(15, TimeUnit.SECONDS)))
                    .containsExactlyInAnyOrder(200, 409);
        }
        var scope = read("/camera-scopes/users/" + user, auth);
        assertThat(scope.path("version").asText()).isEqualTo("1");
        assertThat(scope.path("groupIds")).hasSize(1);
        assertThat(count("camera_user_group_grant", user)).isOne();
    }

    private int saveScopeStatus(
            Csrf auth, String user, String group, CountDownLatch ready, CountDownLatch start)
            throws Exception {
        ready.countDown();
        assertThat(start.await(10, TimeUnit.SECONDS)).isTrue();
        return mvc.perform(
                        put("/camera-scopes/users/" + user)
                                .session(auth.session())
                                .header(auth.header(), auth.token())
                                .contentType("application/json")
                                .content(
                                        json.writeValueAsBytes(
                                                Map.of(
                                                        "version",
                                                        "0",
                                                        "groupIds",
                                                        List.of(group),
                                                        "deviceIds",
                                                        List.of()))))
                .andReturn()
                .getResponse()
                .getStatus();
    }

    @Test
    void sixteenChannelsCountAsOneDeviceInItsDirectGroupAndAncestors() throws Exception {
        var auth = admin();
        String source = source(auth).path("sourceId").asText();
        String root = group(auth, "根组", null),
                left = group(auth, "左组", root),
                right = group(auth, "右组", root);
        device(source, 7000);
        for (int index = 0; index < 16; index++) channel(auth, source, 7000L, left, "画面 " + index);
        var summary = read("/camera-groups/" + root, auth);
        assertThat(summary.path("visibleDeviceCount").asInt()).isOne();
        assertThat(read("/camera-groups/" + left, auth).path("visibleDeviceCount").asInt()).isOne();
        var candidates = read("/camera-scopes/camera-options/page?size=1", auth);
        assertThat(candidates.path("total").asInt()).isOne();
        assertThat(candidates.path("items")).hasSize(1);
        var candidate = candidates.path("items").get(0);
        assertThat(candidate.path("deviceId").asText()).isEqualTo("7000");
        assertThat(candidate.path("name").asText()).isEqualTo("录像机 7000");
        assertThat(candidate.path("groupIds").toString()).isEqualTo("[\"" + left + "\"]");
        assertThat(
                        read("/camera-scopes/camera-options/page?groupId=" + right, auth)
                                .path("total")
                                .asInt())
                .isZero();
        assertThat(read("/camera-scopes/camera-options/page?page=2&size=1", auth).path("items"))
                .isEmpty();
    }

    @Test
    void deviceGrantsCoverSiblingsAndFutureMembersButNotPendingOrOtherDevices() throws Exception {
        var auth = admin();
        var fixture = fixture(auth);
        String user = user(auth, "DeviceViewer");
        var saved = save(auth, user, "0", List.of(), List.of("7000"));
        assertThat(saved.path("deviceIds").get(0).asText()).isEqualTo("7000");
        assertThat(saved.has("cameraIds")).isFalse();
        assertThat(saved.path("deviceGrants").get(0).path("groupIds").toString())
                .isEqualTo("[\"" + fixture.left() + "\"]");
        assertThat(saved.path("effectiveSummary").has("effectiveCameraCount")).isFalse();
        assertThat(saved.path("effectiveSummary").path("effectiveDeviceCount").asInt()).isOne();
        var viewer = viewer(user, "DeviceViewer");
        assertThat(read("/cameras/page", viewer).path("total").asInt()).isEqualTo(2);
        hidden(viewer, fixture.pending());
        hidden(viewer, fixture.other());
        String future = channel(auth, fixture.source(), 7000L, fixture.left(), "未来成员");
        assertThat(read("/cameras/" + future, viewer).path("cameraId").asText()).isEqualTo(future);
        assertThat(read("/cameras/page", viewer).path("total").asInt()).isEqualTo(3);
        var reasons =
                read(
                        "/camera-scopes/users/"
                                + user
                                + "/cameras/"
                                + fixture.second()
                                + "/reasons",
                        auth);
        assertThat(reasons.path("direct").asBoolean()).isTrue();
    }

    @Test
    void groupGrantCoversWholeDeviceAndRecomputesWhenItsLastMemberMovesOut() throws Exception {
        var auth = admin();
        var fixture = fixture(auth);
        String user = user(auth, "GroupDeviceViewer");
        save(auth, user, "0", List.of(fixture.left()), List.of());
        var viewer = viewer(user, "GroupDeviceViewer");
        assertThat(read("/cameras/" + fixture.second(), viewer).path("cameraId").asText())
                .isEqualTo(fixture.second());
        var reason =
                read(
                        "/camera-scopes/users/"
                                + user
                                + "/cameras/"
                                + fixture.second()
                                + "/reasons",
                        auth);
        assertThat(reason.path("direct").asBoolean()).isFalse();
        assertThat(reason.path("groups")).hasSize(1);
        jdbc.update(
                "DELETE FROM camera_device_group WHERE device_id=7000 AND group_id=?",
                fixture.left());
        hidden(viewer, fixture.second());
        hidden(viewer, fixture.first());
    }

    @Test
    void groupCandidatesIncludeAnEnabledDeviceWhoseMatchingGroupMemberIsDisabled()
            throws Exception {
        var auth = admin();
        var fixture = fixture(auth);
        jdbc.update(
                "UPDATE camera_channel SET lifecycle='DISABLED' WHERE id=?",
                Long.valueOf(fixture.second()));
        var candidates = read("/camera-scopes/camera-options/page?groupId=" + fixture.left(), auth);
        assertThat(candidates.path("total").asInt()).isOne();
        assertThat(candidates.path("items").get(0).path("deviceId").asText()).isEqualTo("7000");
        assertThat(candidates.path("items").get(0).path("lifecycle").asText()).isEqualTo("ENABLED");
    }

    @Test
    void rejectsChannelGrantPayloadAndKeepsExistingScope() throws Exception {
        var auth = admin();
        var fixture = fixture(auth);
        String user = user(auth, "StrictDeviceViewer");
        save(auth, user, "0", List.of(), List.of("7000"));
        write(
                put("/camera-scopes/users/" + user),
                auth,
                Map.of(
                        "version",
                        "1",
                        "groupIds",
                        List.of(),
                        "cameraIds",
                        List.of(fixture.first())),
                400);
        write(
                put("/camera-scopes/users/" + user),
                auth,
                Map.of(
                        "version",
                        "1",
                        "groupIds",
                        List.of(),
                        "deviceIds",
                        List.of(),
                        "cameraIds",
                        List.of(fixture.first())),
                400);
        assertThat(read("/camera-scopes/users/" + user, auth).path("version").asText())
                .isEqualTo("1");
        assertThat(count("camera_user_device_grant", user)).isOne();
        var viewer = viewer(user, "StrictDeviceViewer");
        assertThat(read("/camera-devices/page", viewer).path("total").asInt()).isOne();
        assertThat(save(auth, user, "1", List.of(), List.of()).path("deviceIds")).isEmpty();
        hidden(viewer, fixture.second());
    }

    @Test
    void refusesNewDirectGrantToDisabledDevice() throws Exception {
        var auth = admin();
        fixture(auth);
        jdbc.update("UPDATE camera_device SET lifecycle='DISABLED' WHERE id=7000");
        String user = user(auth, "DisabledDeviceViewer");
        write(
                put("/camera-scopes/users/" + user),
                auth,
                Map.of("version", "0", "groupIds", List.of(), "deviceIds", List.of("7000")),
                400);
    }

    @Test
    void deviceGrantReferencesBlockOrphaningAndUserDeletionCascades() throws Exception {
        var auth = admin();
        String source = source(auth).path("sourceId").asText(), group = group(auth, "设备删除", null);
        device(source, 7000);
        String channel = channel(auth, source, 7000L, group, "最后画面");
        String user = user(auth, "ReferencedDeviceViewer");
        save(auth, user, "0", List.of(), List.of("7000"));
        mvc.perform(
                        delete("/cameras/" + channel)
                                .session(auth.session())
                                .header(auth.header(), auth.token())
                                .header("If-Match", "\"0\""))
                .andExpect(status().isConflict());
        mvc.perform(
                        delete("/user/" + user)
                                .session(auth.session())
                                .header(auth.header(), auth.token())
                                .header("If-Match", "\"0\""))
                .andExpect(status().isOk());
        assertThat(count("camera_user_device_grant", user)).isZero();
        mvc.perform(
                        delete("/cameras/" + channel)
                                .session(auth.session())
                                .header(auth.header(), auth.token())
                                .header("If-Match", "\"0\""))
                .andExpect(status().isOk());
        mvc.perform(
                        delete("/camera-devices/7000")
                                .session(auth.session())
                                .header(auth.header(), auth.token())
                                .header("If-Match", "\"0\""))
                .andExpect(status().isOk());
    }

    @Test
    void singlePlacementRejectsTwoGroupsAndRecomputesAccessOnMove() throws Exception {
        var auth = admin();
        String left = group(auth, "第一组", null);
        String right = group(auth, "第二组", null);
        String outside = group(auth, "其他组", null);
        String user = user(auth, "MultiGroupViewer");
        save(auth, user, "0", List.of(left, right), List.of());
        var viewer = viewer(user, "MultiGroupViewer");

        var device =
                write(
                        post("/camera-devices"),
                        auth,
                        Map.of(
                                "clientRequestId",
                                requestId(),
                                "localName",
                                "迁移设备",
                                "deviceType",
                                "NVR"),
                        201);
        String deviceId = device.path("deviceId").asText();
        String sourceId = source(auth).path("sourceId").asText();
        var request = new java.util.LinkedHashMap<>(cameraBody(sourceId, "首路", requestId()));
        request.put("deviceVersion", "0");
        String channel =
                write(post("/camera-devices/" + deviceId + "/channels"), auth, request, 201)
                        .path("channelId")
                        .asText();
        hidden(viewer, channel);

        write(
                post("/camera-devices/" + deviceId + "/groups/preview"),
                auth,
                Map.of("version", "1", "groupIds", List.of(left, right)),
                400);
        var first = changeGroups(auth, deviceId, "1", List.of(left), 0);
        org.assertj.core.api.Assertions.assertThatThrownBy(
                        () ->
                                jdbc.update(
                                        "INSERT INTO camera_device_group(device_id,group_id) VALUES(?,?)",
                                        deviceId,
                                        right))
                .isInstanceOf(org.springframework.dao.DuplicateKeyException.class);
        assertThat(first.path("groupIds")).hasSize(1);
        assertThat(first.path("lifecycle").asText()).isEqualTo("ENABLED");
        assertThat(read("/camera-devices/page", viewer).path("total").asInt()).isOne();
        assertThat(read("/cameras/" + channel, viewer).path("name").asText()).isEqualTo("首路");

        var onlyRight =
                changeGroups(auth, deviceId, first.path("version").asText(), List.of(right), 0);
        assertThat(read("/camera-devices/page", viewer).path("total").asInt()).isOne();
        assertThat(read("/cameras/" + channel, viewer).path("name").asText()).isEqualTo("首路");
        changeGroups(auth, deviceId, onlyRight.path("version").asText(), List.of(outside), 1);
        assertThat(read("/camera-devices/page", viewer).path("total").asInt()).isZero();
        hidden(viewer, channel);
    }

    private JsonNode changeGroups(
            Csrf auth, String deviceId, String version, List<String> groups, int lost)
            throws Exception {
        String endpoint = "/camera-devices/" + deviceId + "/groups";
        var preview =
                write(
                        post(endpoint + "/preview"),
                        auth,
                        Map.of("version", version, "groupIds", groups),
                        200);
        assertThat(preview.path("lostUserCount").asInt()).isEqualTo(lost);
        return write(
                put(endpoint),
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
    void movingAGroupDoesNotAffectASiblingGrant() throws Exception {
        var auth = admin();
        var fixture = fixture(auth);
        String destination = group(auth, "另一区域", null), user = user(auth, "DeviceMoveViewer");
        save(auth, user, "0", List.of(fixture.right()), List.of());
        var preview =
                write(
                        post("/camera-groups/" + fixture.left() + "/move-preview"),
                        auth,
                        Map.of("version", "0", "targetParentId", destination),
                        200);
        assertThat(preview.path("authorizationImpact").path("lostUserCount").asInt()).isZero();
        assertThat(preview.path("authorizationImpact").path("gainedUserCount").asInt()).isZero();
    }

    @Test
    void movingTheDeviceInvalidatesPreparedChannelLifecycleWithoutChangingGroups()
            throws Exception {
        var auth = admin();
        var fixture = fixture(auth);
        addFixtureGroup(7000L, fixture.right());
        String channel = "/cameras/" + fixture.first();
        var input = Map.of("cameraVersion", "0", "targetLifecycle", "DISABLED");
        var old = write(post(channel + "/lifecycle-preview"), auth, input, 200);
        addFixtureGroup(7000L, fixture.left());
        write(
                put(channel),
                auth,
                Map.of(
                        "version",
                        "0",
                        "lifecycle",
                        "DISABLED",
                        "confirmation",
                        old.path("confirmation").asText()),
                409);
        var prepared = write(post(channel + "/lifecycle-preview"), auth, input, 200);
        String sibling = "/cameras/" + fixture.second();
        var siblingPreview = write(post(sibling + "/lifecycle-preview"), auth, input, 200);
        write(
                put(sibling),
                auth,
                Map.of(
                        "version",
                        "0",
                        "lifecycle",
                        "DISABLED",
                        "confirmation",
                        siblingPreview.path("confirmation").asText()),
                200);
        write(
                put(channel),
                auth,
                Map.of(
                        "version",
                        "0",
                        "lifecycle",
                        "DISABLED",
                        "confirmation",
                        prepared.path("confirmation").asText()),
                409);
        var fresh = write(post(channel + "/lifecycle-preview"), auth, input, 200);
        var disabled =
                write(
                        put(channel),
                        auth,
                        Map.of(
                                "version",
                                "0",
                                "lifecycle",
                                "DISABLED",
                                "confirmation",
                                fresh.path("confirmation").asText()),
                        200);
        assertThat(disabled.path("lifecycle").asText()).isEqualTo("DISABLED");
        assertThat(read("/camera-devices/7000/groups", auth).path("groupIds").toString())
                .isEqualTo("[\"" + fixture.left() + "\"]");
    }

    private record Fixture(
            String source,
            String left,
            String right,
            String first,
            String second,
            String pending,
            String other) {}

    private Fixture fixture(Csrf auth) throws Exception {
        String source = source(auth).path("sourceId").asText(),
                left = group(auth, "厂区左", null),
                right = group(auth, "厂区右", null);
        device(source, 7000);
        device(source, 7001);
        String first = channel(auth, source, 7000L, left, "画面一"),
                second = channel(auth, source, 7000L, left, "画面二");
        String pending = channel(auth, source, 7000L, null, "待归档"),
                other = channel(auth, source, 7001L, right, "另一设备");
        return new Fixture(source, left, right, first, second, pending, other);
    }

    private void device(String source, long id) {
        jdbc.update(
                "INSERT INTO camera_device(id,device_type,local_name) VALUES(?,'NVR',?)",
                id,
                "录像机 " + id);
        jdbc.update(
                "INSERT INTO camera_device_source(source_id,external_device_key,device_id) VALUES(?,?,?)",
                Long.valueOf(source),
                "recorder-" + id,
                id);
    }

    private String channel(Csrf auth, String source, Long device, String group, String name)
            throws Exception {
        String id = camera(auth, source, name).path("cameraId").asText();
        jdbc.update(
                "UPDATE camera_channel SET device_id=?,lifecycle=? WHERE id=?",
                device,
                group == null ? "PENDING_ASSIGNMENT" : "ENABLED",
                Long.valueOf(id));
        if (group != null) addFixtureGroup(device, group);
        return id;
    }

    private String group(Csrf auth, String name, String parent) throws Exception {
        return write(
                        post("/camera-groups"),
                        auth,
                        parent == null
                                ? Map.of("name", name)
                                : Map.of("name", name, "parentId", parent),
                        201)
                .path("groupId")
                .asText();
    }

    private String user(Csrf auth, String name) throws Exception {
        return write(post("/user"), auth, Map.of("username", name), 201).path("id").asText();
    }

    private Csrf viewer(String user, String name) throws Exception {
        jdbc.update(
                "UPDATE sys_user SET status=1,must_change_password=FALSE WHERE id=?",
                Long.valueOf(user));
        jdbc.update("INSERT INTO sys_role(id,code,name) VALUES(9001,'DEVICE_VIEWER','设备查看')");
        jdbc.update("INSERT INTO sys_role_menu(role_id,menu_id) VALUES(9001,1101)");
        jdbc.update(
                "INSERT INTO sys_user_role(user_id,role_id) VALUES(?,9001)", Long.valueOf(user));
        return login(name, "Initial1!");
    }

    private JsonNode save(
            Csrf auth, String user, String version, List<String> groups, List<String> devices)
            throws Exception {
        return write(
                put("/camera-scopes/users/" + user),
                auth,
                Map.of("version", version, "groupIds", groups, "deviceIds", devices),
                200);
    }

    private int count(String table, String user) {
        return jdbc.queryForObject(
                "SELECT COUNT(*) FROM " + table + " WHERE user_id=?",
                Integer.class,
                Long.valueOf(user));
    }

    private void hidden(Csrf viewer, String camera) throws Exception {
        mvc.perform(get("/cameras/" + camera).session(viewer.session()))
                .andExpect(status().isNotFound());
    }
}
