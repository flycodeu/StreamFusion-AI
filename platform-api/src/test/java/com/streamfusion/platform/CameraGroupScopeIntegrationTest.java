package com.streamfusion.platform;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.JsonNode;
import com.streamfusion.platform.support.CameraTestSupport;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class CameraGroupScopeIntegrationTest extends CameraTestSupport {
    @Test
    void rootUniquenessMoveConfirmationCyclesAndReferencesAreEnforced() throws Exception {
        Csrf auth = admin();
        String a = group(auth, "AreaA", null);
        String b = group(auth, "AreaB", null);
        write(post("/camera-groups"), auth, Map.of("name", "areaa"), 409);
        var invalidUpdate = new java.util.HashMap<String, Object>();
        invalidUpdate.put("version", "0");
        invalidUpdate.put("name", null);
        write(put("/camera-groups/" + a), auth, invalidUpdate, 400);
        invalidUpdate.remove("name");
        invalidUpdate.put("sortOrder", null);
        write(put("/camera-groups/" + a), auth, invalidUpdate, 400);
        write(post("/camera-groups"), auth, Map.of("name", "含\u0001控制字符"), 400);
        String child = group(auth, "工作区", a);
        JsonNode preview =
                write(
                        post("/camera-groups/" + child + "/move-preview"),
                        auth,
                        Map.of("version", "0", "targetParentId", b),
                        200);
        write(put("/camera-groups/" + b), auth, Map.of("version", "0", "name", "已变更目标"), 200);
        write(
                put("/camera-groups/" + child),
                auth,
                Map.of(
                        "version",
                        "0",
                        "parentId",
                        b,
                        "confirmation",
                        preview.path("confirmation").asText()),
                409);
        JsonNode fresh =
                write(
                        post("/camera-groups/" + child + "/move-preview"),
                        auth,
                        Map.of("version", "0", "targetParentId", b),
                        200);
        JsonNode moved =
                write(
                        put("/camera-groups/" + child),
                        auth,
                        Map.of(
                                "version",
                                "0",
                                "parentId",
                                b,
                                "confirmation",
                                fresh.path("confirmation").asText()),
                        200);
        assertThat(moved.path("parentId").asText()).isEqualTo(b);
        assertThat(moved.path("version").asText()).isEqualTo("1");
        write(
                post("/camera-groups/" + b + "/move-preview"),
                auth,
                Map.of("version", "1", "targetParentId", child),
                409);
        mvc.perform(
                        delete("/camera-groups/" + b)
                                .session(auth.session())
                                .header(auth.header(), auth.token())
                                .header("If-Match", "\"1\""))
                .andExpect(status().isConflict());
        assertThat(read("/camera-groups?parentId=" + b, auth).path("items")).hasSize(1);
    }

    @Test
    void scopeUpdatesRetainDisabledExistingGrantsButRejectNewDisabledGrants() throws Exception {
        Csrf auth = admin();
        String sourceId = source(auth).path("sourceId").asText();
        String first = camera(auth, sourceId, "既有授权").path("cameraId").asText();
        String second = camera(auth, sourceId, "未曾授权").path("cameraId").asText();
        String group = group(auth, "安全区域", null);
        archive(auth, first, group);
        archive(auth, second, group);
        String user =
                write(post("/user"), auth, Map.of("username", "ScopeWorker"), 201)
                        .path("id")
                        .asText();
        JsonNode saved =
                write(
                        put("/camera-scopes/users/" + user),
                        auth,
                        Map.of(
                                "version",
                                "0",
                                "groupIds",
                                List.of(),
                                "deviceIds",
                                List.of(deviceOfChannel(first))),
                        200);
        assertThat(saved.path("version").asText()).isEqualTo("1");
        assertThat(saved.path("updatedBy").asText()).isNotBlank();
        disable(auth, first);
        disable(auth, second);
        jdbc.update(
                "UPDATE camera_device SET lifecycle='DISABLED' WHERE id IN (?,?)",
                deviceOfChannel(first),
                deviceOfChannel(second));
        write(
                put("/camera-scopes/users/" + user),
                auth,
                Map.of(
                        "version",
                        "1",
                        "groupIds",
                        List.of(),
                        "deviceIds",
                        List.of(deviceOfChannel(first), deviceOfChannel(second))),
                400);
        JsonNode retained =
                write(
                        put("/camera-scopes/users/" + user),
                        auth,
                        Map.of(
                                "version",
                                "1",
                                "groupIds",
                                List.of(group),
                                "deviceIds",
                                List.of(deviceOfChannel(first))),
                        200);
        assertThat(retained.path("deviceGrants").get(0).path("lifecycle").asText())
                .isEqualTo("DISABLED");
        assertThat(retained.path("effectiveSummary").path("enabledDeviceCount").asLong()).isZero();
        write(
                put("/camera-scopes/users/" + user),
                auth,
                Map.of("version", "1", "groupIds", List.of(), "deviceIds", List.of()),
                409);
        write(
                put("/camera-scopes/users/" + user),
                auth,
                Map.of("version", "2", "groupIds", List.of(group), "deviceIds", List.of()),
                200);
        assertThat(
                        jdbc.queryForObject(
                                "SELECT COUNT(*) FROM camera_user_device_grant WHERE user_id=?",
                                Integer.class,
                                Long.valueOf(user)))
                .isZero();
        assertThat(
                        jdbc.queryForObject(
                                "SELECT COUNT(*) FROM camera_user_group_grant WHERE user_id=?",
                                Integer.class,
                                Long.valueOf(user)))
                .isOne();
    }

    @Test
    void authorizationChangeInvalidatesPreparedCameraAssignment() throws Exception {
        Csrf auth = admin();
        String sourceId = source(auth).path("sourceId").asText();
        String camera = camera(auth, sourceId, "待归档").path("cameraId").asText();
        String group = group(auth, "影响范围", null);
        String user =
                write(post("/user"), auth, Map.of("username", "FutureViewer"), 201)
                        .path("id")
                        .asText();
        JsonNode old =
                write(
                        post("/cameras/" + camera + "/move-preview"),
                        auth,
                        Map.of("cameraVersion", "0", "targetGroupId", group),
                        200);
        write(
                put("/camera-scopes/users/" + user),
                auth,
                Map.of("version", "0", "groupIds", List.of(group), "deviceIds", List.of()),
                200);
        write(
                put("/cameras/" + camera),
                auth,
                Map.of(
                        "version",
                        "0",
                        "groupId",
                        group,
                        "lifecycle",
                        "ENABLED",
                        "confirmation",
                        old.path("confirmation").asText()),
                409);
        assertThat(read("/cameras/" + camera, auth).path("lifecycle").asText())
                .isEqualTo("PENDING_ASSIGNMENT");
        JsonNode fresh =
                write(
                        post("/cameras/" + camera + "/move-preview"),
                        auth,
                        Map.of("cameraVersion", "0", "targetGroupId", group),
                        200);
        assertThat(fresh.path("authorizationImpact").path("gainedUserCount").asLong()).isOne();
        write(
                put("/cameras/" + camera),
                auth,
                Map.of(
                        "version",
                        "0",
                        "groupId",
                        group,
                        "lifecycle",
                        "ENABLED",
                        "confirmation",
                        fresh.path("confirmation").asText()),
                200);
    }

    @Test
    void groupMoveRejectsChangedCameraSetAndOptionsHonorDescendants() throws Exception {
        Csrf auth = admin();
        String sourceId = source(auth).path("sourceId").asText();
        String root = group(auth, "原区域", null);
        String child = group(auth, "子区域", root);
        String destination = group(auth, "目标区域", null);
        JsonNode preview =
                write(
                        post("/camera-groups/" + child + "/move-preview"),
                        auth,
                        Map.of("version", "0", "targetParentId", destination),
                        200);
        String camera = camera(auth, sourceId, "新增影响通道").path("cameraId").asText();
        archive(auth, camera, child);
        write(
                put("/camera-groups/" + child),
                auth,
                Map.of(
                        "version",
                        "0",
                        "parentId",
                        destination,
                        "confirmation",
                        preview.path("confirmation").asText()),
                409);
        assertThat(read("/camera-scopes/camera-options/page?groupId=" + root, auth).path("items"))
                .isEmpty();
        assertThat(
                        read(
                                        "/camera-scopes/camera-options/page?groupId="
                                                + root
                                                + "&includeDescendants=true",
                                        auth)
                                .path("items"))
                .hasSize(1);
        assertThat(read("/camera-groups/" + root, auth).path("visibleDeviceCount").asLong())
                .isOne();
        assertThat(
                        read("/camera-groups?parentId=" + root, auth)
                                .path("items")
                                .get(0)
                                .path("visibleDeviceCount")
                                .asLong())
                .isOne();
        JsonNode users = read("/camera-scopes/user-options", auth);
        assertThat(users.path("items").get(0).path("isSuperAdmin").asBoolean()).isTrue();
    }

    @Test
    void scopeAccountsIncludeDepartmentsAndDepartmentSearchKeepsUniqueUsers() throws Exception {
        Csrf auth = admin();
        String user =
                write(
                                post("/user"),
                                auth,
                                Map.of(
                                        "username",
                                        "DepartmentScopeUser",
                                        "departmentIds",
                                        List.of("2002", "2003")),
                                201)
                        .path("id")
                        .asText();
        write(post("/user"), auth, Map.of("username", "WithoutDepartment"), 201);
        JsonNode matches = scopeUsers(auth, "部门", 1);
        assertThat(matches.path("total").asInt()).isOne();
        assertThat(matches.path("items")).hasSize(1);
        JsonNode item = matches.path("items").get(0);
        assertThat(item.path("userId").asText()).isEqualTo(user);
        assertThat(item.path("departments")).hasSize(2);
        assertThat(item.path("departments").get(0).path("name").asText()).isEqualTo("研发部门");
        assertThat(item.path("departments").get(1).path("name").asText()).isEqualTo("运维部门");
        assertThat(item.has("password")).isFalse();
        assertThat(
                        read("/camera-scopes/user-options?name=WithoutDepartment", auth)
                                .path("items")
                                .get(0)
                                .path("departments"))
                .isEmpty();
        assertThat(scopeUsers(auth, "%", 20).path("total").asInt()).isZero();
        assertThat(
                        read("/camera-scopes/user-options?name=DepartmentScopeUser", auth)
                                .path("total")
                                .asInt())
                .isOne();
    }

    @Test
    void scopeGroupTreeWorksWithOnlyTheScopePageAndPreservesParentIds() throws Exception {
        Csrf auth = admin();
        String root = group(auth, "授权根组", null);
        String child = group(auth, "同名 / 下级", root);
        jdbc.update("DELETE FROM sys_role_menu WHERE menu_id IN (1101,1103,1105,1106)");
        JsonNode tree = read("/camera-scopes/group-options/tree", auth);
        assertThat(tree).hasSize(2);
        JsonNode descendant =
                java.util.stream.StreamSupport.stream(tree.spliterator(), false)
                        .filter(row -> child.equals(row.path("groupId").asText()))
                        .findFirst()
                        .orElseThrow();
        assertThat(descendant.path("parentId").asText()).isEqualTo(root);
        assertThat(read("/camera-scopes/user-options", auth).path("items")).hasSize(1);
        mvc.perform(get("/camera-groups/tree").session(auth.session()))
                .andExpect(status().isForbidden());
    }

    @Test
    void scopePageDoesNotAllowOrdinaryAccountsToReadDepartmentsOrGrantGroups() throws Exception {
        Csrf auth = admin();
        String user =
                write(post("/user"), auth, Map.of("username", "ScopeReader"), 201)
                        .path("id")
                        .asText();
        jdbc.update(
                "UPDATE sys_user SET must_change_password=FALSE WHERE id=?", Long.valueOf(user));
        jdbc.update("INSERT INTO sys_role(id,code,name) VALUES(9001,'SCOPE_READER','相机授权页面')");
        jdbc.update("INSERT INTO sys_role_menu(role_id,menu_id) VALUES(9001,1104)");
        jdbc.update(
                "INSERT INTO sys_user_role(user_id,role_id) VALUES(?,9001)", Long.valueOf(user));
        Csrf ordinary = login("ScopeReader", "Initial1!");
        mvc.perform(get("/camera-scopes/group-options/tree").session(ordinary.session()))
                .andExpect(status().isForbidden());
        mvc.perform(get("/camera-scopes/user-options").session(ordinary.session()))
                .andExpect(status().isForbidden());
    }

    private String group(Csrf auth, String name, String parent) throws Exception {
        Object body =
                parent == null ? Map.of("name", name) : Map.of("name", name, "parentId", parent);
        return write(post("/camera-groups"), auth, body, 201).path("groupId").asText();
    }

    private JsonNode scopeUsers(Csrf auth, String name, int size) throws Exception {
        var response =
                mvc.perform(
                                get("/camera-scopes/user-options")
                                        .param("name", name)
                                        .param("size", Integer.toString(size))
                                        .session(auth.session()))
                        .andExpect(status().isOk())
                        .andReturn()
                        .getResponse();
        return json.readTree(response.getContentAsByteArray()).path("data");
    }

    private void archive(Csrf auth, String camera, String group) throws Exception {
        JsonNode preview =
                write(
                        post("/cameras/" + camera + "/move-preview"),
                        auth,
                        Map.of("cameraVersion", "0", "targetGroupId", group),
                        200);
        write(
                put("/cameras/" + camera),
                auth,
                Map.of(
                        "version",
                        "0",
                        "groupId",
                        group,
                        "lifecycle",
                        "ENABLED",
                        "confirmation",
                        preview.path("confirmation").asText()),
                200);
    }

    private void disable(Csrf auth, String camera) throws Exception {
        JsonNode preview =
                write(
                        post("/cameras/" + camera + "/lifecycle-preview"),
                        auth,
                        Map.of("cameraVersion", "1", "targetLifecycle", "DISABLED"),
                        200);
        write(
                put("/cameras/" + camera),
                auth,
                Map.of(
                        "version",
                        "1",
                        "lifecycle",
                        "DISABLED",
                        "confirmation",
                        preview.path("confirmation").asText()),
                200);
    }
}
