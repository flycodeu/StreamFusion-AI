package com.streamfusion.platform.media.preview;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.streamfusion.platform.support.CameraTestSupport;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * Exercises the preview HTTP boundary and its real SQL visibility rules without contacting media.
 */
class PreviewCatalogIntegrationTest extends CameraTestSupport {
    @Test
    void paginatesAndSearchesMetadataWithoutExposingSourceLocators() throws Exception {
        var auth = admin();
        String source = source(auth).path("sourceId").asText();
        String first = camera(auth, source, "厂区北门").path("cameraId").asText();
        String middle = camera(auth, source, "车间通道").path("cameraId").asText();
        String last = camera(auth, source, "厂区南门").path("cameraId").asText();

        String group = group(auth, "预览目录", null);
        for (String id : List.of(first, middle, last)) assign(id, group, "ENABLED");
        var page = read("/preview/devices?size=1", auth);
        assertThat(page.path("page").asInt()).isOne();
        assertThat(page.path("size").asInt()).isOne();
        assertThat(page.path("total").asInt()).isEqualTo(3);
        assertThat(page.path("items")).hasSize(1);
        var device = page.path("items").get(0);
        assertThat(device.path("deviceId").asText()).isEqualTo(deviceOfChannel(last));
        assertThat(device.path("channelCount").asInt()).isOne();
        assertThat(device.has("profiles")).isFalse();
        var channel = read("/preview/channels/" + last, auth);
        assertThat(channel.path("channelId").asText()).isEqualTo(last);
        assertThat(channel.path("deviceName").asText()).isEqualTo("厂区南门");
        assertThat(channel.path("profiles")).hasSize(2);
        assertThat(channel.path("profiles").get(0).path("usage").asText()).isEqualTo("MAIN");
        assertThat(channel.path("profiles").get(1).path("usage").asText()).isEqualTo("SUB");
        assertThat(channel.path("defaultPreviewProfileId").asText())
                .isEqualTo(channel.path("profiles").get(0).path("streamProfileId").asText());
        for (var profile : channel.path("profiles")) {
            assertThat(profile.path("enabled").asBoolean()).isTrue();
            assertThat(profile.path("configured").asBoolean()).isTrue();
            assertThat(profile.has("locator")).isFalse();
            assertThat(profile.has("sourceId")).isFalse();
        }
        assertThat(page.toString() + channel)
                .doesNotContain("/private-main", "/private-sub", "10.0.1.5", "Ciphertext");
        assertThat(
                        read("/preview/devices?size=1&page=2", auth)
                                .path("items")
                                .get(0)
                                .path("deviceId")
                                .asText())
                .isEqualTo(deviceOfChannel(middle));
        var filtered = read("/preview/devices?name=厂区&size=1&page=2", auth);
        assertThat(filtered.path("total").asInt()).isEqualTo(2);
        assertThat(filtered.path("items").get(0).path("deviceId").asText())
                .isEqualTo(deviceOfChannel(first));
        assertThat(read("/preview/devices?size=1&page=4", auth).path("items")).isEmpty();
    }

    @Test
    void deviceFilterReturnsItsChannelsAndKeepsIndependentDevicesSeparate() throws Exception {
        var auth = admin();
        String source = source(auth).path("sourceId").asText();
        String first = camera(auth, source, "双目通道1").path("cameraId").asText();
        String second = camera(auth, source, "双目通道2").path("cameraId").asText();
        String other = camera(auth, source, "其他设备通道").path("cameraId").asText();
        String orphan = camera(auth, source, "独立相机").path("cameraId").asText();
        device(source, 701, "双目相机", "双目相机本地名称");
        device(source, 702, "其他设备", null);
        jdbc.update("UPDATE camera_channel SET device_id=701 WHERE id IN (?,?)", first, second);
        jdbc.update("UPDATE camera_channel SET device_id=702 WHERE id=?", other);

        String root = group(auth, "厂区", null);
        for (String id : List.of(first, second, other, orphan)) assign(id, root, "ENABLED");
        assertThat(read("/preview/devices", auth).path("total").asLong()).isEqualTo(3);
        var page = read("/preview/devices/701/channels?size=1", auth);
        assertThat(page.path("total").asInt()).isEqualTo(2);
        assertThat(page.path("items")).hasSize(1);
        var channel = page.path("items").get(0);
        assertThat(channel.path("channelId").asText()).isEqualTo(first);
        assertThat(channel.path("deviceId").asText()).isEqualTo("701");
        assertThat(channel.path("deviceName").asText()).isEqualTo("双目相机本地名称");
        assertThat(channel.path("profiles")).hasSize(2);
        assertThat(
                        read("/preview/devices/701/channels?size=1&page=2", auth)
                                .path("items")
                                .get(0)
                                .path("channelId")
                                .asText())
                .isEqualTo(second);
        assertThat(
                        read("/preview/devices/" + deviceOfChannel(orphan) + "/channels", auth)
                                .path("items")
                                .get(0)
                                .path("channelId")
                                .asText())
                .isEqualTo(orphan);
        mvc.perform(get("/preview/devices/d701/channels").session(auth.session()))
                .andExpect(status().isBadRequest());
        mvc.perform(get("/preview/devices/999/channels").session(auth.session()))
                .andExpect(status().isNotFound());
    }

    @Test
    void ordinaryScopeFiltersDeviceChannelsAndRefreshesWithinAnExistingSession() throws Exception {
        var auth = admin();
        String source = source(auth).path("sourceId").asText();
        String direct = camera(auth, source, "直接授权通道").path("cameraId").asText();
        String hidden = camera(auth, source, "同设备隐藏通道").path("cameraId").asText();
        String grouped = camera(auth, source, "子区域授权通道").path("cameraId").asText();
        String disabled = camera(auth, source, "已停用通道").path("cameraId").asText();
        String root = group(auth, "授权区域", null);
        String child = group(auth, "授权子区域", root);
        String other = group(auth, "其他区域", null);
        device(source, 701, "双通道设备", null);
        jdbc.update("UPDATE camera_channel SET device_id=701 WHERE id IN (?,?)", direct, hidden);
        assign(direct, other, "ENABLED");
        assign(hidden, other, "ENABLED");
        assign(grouped, child, "ENABLED");
        assign(disabled, child, "DISABLED");
        String user = ordinaryUser(auth, "PreviewWorker", true);
        write(
                put("/camera-scopes/users/" + user),
                auth,
                Map.of(
                        "version",
                        "0",
                        "groupIds",
                        List.of(root),
                        "deviceIds",
                        List.of(deviceOfChannel(direct))),
                200);
        var worker = login("PreviewWorker", "Initial1!");

        var catalog = read("/preview/devices", worker);
        assertThat(catalog.path("total").asInt()).isEqualTo(2);
        assertThat(catalog.path("items"))
                .extracting(row -> row.path("deviceId").asText())
                .containsExactlyInAnyOrder("701", deviceOfChannel(grouped));
        var device = read("/preview/devices/701/channels", worker);
        assertThat(device.path("total").asInt()).isEqualTo(2);
        assertThat(device.path("items"))
                .extracting(row -> row.path("channelId").asText())
                .containsExactlyInAnyOrder(direct, hidden);
        assertThat(read("/preview/devices?name=隐藏", worker).path("total").asInt()).isEqualTo(1);
        assertThat(
                        read("/preview/devices/" + deviceOfChannel(disabled) + "/channels", worker)
                                .path("total")
                                .asLong())
                .isZero();
        mvc.perform(get("/preview/channels/" + disabled).session(worker.session()))
                .andExpect(status().isNotFound());

        write(
                put("/camera-scopes/users/" + user),
                auth,
                Map.of("version", "1", "groupIds", List.of(), "deviceIds", List.of()),
                200);
        assertThat(read("/preview/devices", worker).path("total").asInt()).isZero();
        mvc.perform(get("/preview/devices/701/channels").session(worker.session()))
                .andExpect(status().isNotFound());
        mvc.perform(get("/preview/channels/" + hidden).session(worker.session()))
                .andExpect(status().isNotFound());
    }

    @Test
    void rejectsMissingPagePermissionAndMalformedDeviceFilters() throws Exception {
        mvc.perform(get("/preview/devices")).andExpect(status().isUnauthorized());
        var auth = admin();
        ordinaryUser(auth, "PreviewNoPage", false);
        var noPage = login("PreviewNoPage", "Initial1!");
        mvc.perform(get("/preview/devices").session(noPage.session()))
                .andExpect(status().isForbidden());
        for (String device : List.of("d701", "0", "-1", "9223372036854775808")) {
            mvc.perform(get("/preview/devices/" + device + "/channels").session(auth.session()))
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.code").value("VALIDATION_ERROR"));
        }
    }

    private String ordinaryUser(Csrf auth, String username, boolean cameraPage) throws Exception {
        String user =
                write(post("/user"), auth, Map.of("username", username), 201).path("id").asText();
        jdbc.update("UPDATE sys_user SET status=1,must_change_password=FALSE WHERE id=?", user);
        if (cameraPage) {
            jdbc.update(
                    "INSERT INTO sys_role(id,code,name,status,version) VALUES(8901,'PREVIEW_TEST','预览测试','ENABLED',0)");
            jdbc.update("INSERT INTO sys_user_role(user_id,role_id) VALUES(?,8901)", user);
            jdbc.update(
                    "INSERT INTO sys_role_menu(role_id,menu_id) SELECT 8901,id FROM sys_menu WHERE type='PAGE' AND module_key='camera'");
        }
        return user;
    }

    private String group(Csrf auth, String name, String parent) throws Exception {
        Map<String, Object> body =
                parent == null ? Map.of("name", name) : Map.of("name", name, "parentId", parent);
        return write(post("/camera-groups"), auth, body, 201).path("groupId").asText();
    }

    private void assign(String channel, String group, String lifecycle) {
        setChannelPlacement(channel, group, lifecycle);
    }

    private void device(String source, long id, String name, String localName) {
        jdbc.update(
                "INSERT INTO camera_device(id,source_name,local_name,device_type,version,created_at,updated_at) VALUES(?,?,?,'IPC',0,CURRENT_TIMESTAMP,CURRENT_TIMESTAMP)",
                id,
                name,
                localName);
        jdbc.update(
                "INSERT INTO camera_device_source(source_id,external_device_key,device_id) VALUES(?,?,?)",
                Long.valueOf(source),
                "device-" + id,
                id);
    }
}
