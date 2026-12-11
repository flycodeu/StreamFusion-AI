package com.streamfusion.platform;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.JsonNode;
import com.streamfusion.platform.support.CameraTestSupport;
import java.util.Map;
import org.junit.jupiter.api.Test;

class CameraDeviceDeleteIntegrationTest extends CameraTestSupport {
    private static final String DEVICE = "/camera-devices/701/asset";

    private String device(Csrf auth, int count) throws Exception {
        String sourceId = source(auth).path("sourceId").asText();
        jdbc.update(
                "INSERT INTO camera_device(id,source_name,device_type,version,created_at,updated_at) VALUES(701,'测试设备','IPC',0,CURRENT_TIMESTAMP,CURRENT_TIMESTAMP)");
        jdbc.update(
                "INSERT INTO camera_device_source(source_id,external_device_key,device_id) VALUES(?,'device-701',701)",
                sourceId);
        for (int i = 1; i <= count; i++) {
            jdbc.update(
                    "INSERT INTO camera_channel(id,source_id,device_id,name,lifecycle,mapping_origin,version,created_at,updated_at) VALUES(?,?,701,?,'PENDING_ASSIGNMENT','MANUAL',0,CURRENT_TIMESTAMP,CURRENT_TIMESTAMP)",
                    800 + i,
                    sourceId,
                    "通道" + i);
            jdbc.update(
                    "INSERT INTO camera_channel_source(source_id,external_channel_key,channel_id) VALUES(?,?,?)",
                    sourceId,
                    "channel-" + i,
                    800 + i);
        }
        return sourceId;
    }

    private JsonNode impact(Csrf auth) throws Exception {
        return read(DEVICE + "/delete-impact", auth);
    }

    private JsonNode deleteDevice(Csrf auth, JsonNode impact, int expected) throws Exception {
        return write(
                delete(DEVICE).header("If-Match", "\"" + impact.path("revision").asText() + "\""),
                auth,
                Map.of(),
                expected);
    }

    private int count(String sql, Object... args) {
        return jdbc.queryForObject(sql, Integer.class, args);
    }

    @Test
    void protectsPublishedProfileAndReleasesCameraAfterTaskDeletion() throws Exception {
        var auth = admin();
        var channel = camera(auth, source(auth).path("sourceId").asText(), "算法绑定");
        String cameraId = channel.path("cameraId").asText();
        String path = "/cameras/" + cameraId;
        var profiles = read(path + "/profiles", auth);
        String draft = profiles.get(0).path("streamProfileId").asText();
        String published = profiles.get(1).path("streamProfileId").asText();
        jdbc.update(
                """
                INSERT INTO algo_task(id,camera_id,stream_profile_id,name,published_version,desired_state,
                    actual_state,created_by,updated_by,updated_at)
                    VALUES(991,?,?, '测试任务',1,'RUNNING','WAITING_NODE',1,1,CURRENT_TIMESTAMP)
                """,
                cameraId,
                draft);
        jdbc.update(
                """
                INSERT INTO algo_task_version(task_id,task_version,camera_id,stream_profile_id,
                    config_json,published_by,published_at) VALUES (991,1,?,?,'{}',1,CURRENT_TIMESTAMP)
                """,
                cameraId,
                published);
        mvc.perform(
                        delete(path + "/profiles/" + published)
                                .session(auth.session())
                                .header(auth.header(), auth.token())
                                .header("If-Match", "\"0\""))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("CAMERA_REFERENCED"))
                .andExpect(jsonPath("$.data.references[0].type").value("ALGORITHM_TASK"));
        write(
                delete("/algorithm/tasks/991")
                        .header("If-Match", "\"0\"")
                        .header("Idempotency-Key", java.util.UUID.randomUUID()),
                auth,
                Map.of(),
                200);
        write(delete(path).header("If-Match", "\"0\""), auth, Map.of(), 200);
        assertThat(count("SELECT COUNT(*) FROM camera_channel WHERE id=?", cameraId)).isZero();
        assertThat(count("SELECT COUNT(*) FROM algo_task_version WHERE task_id=991")).isOne();
    }

    @Test
    void deletesEveryChannelAndExclusiveSourceIncludingConfiguredStreams() throws Exception {
        var auth = admin();
        String sourceId = device(auth, 100);
        var channel = new java.util.LinkedHashMap<>(cameraBody(sourceId, "有默认码流的通道", requestId()));
        channel.put("deviceVersion", "0");
        write(post("/camera-devices/701/channels"), auth, channel, 201);
        var impact = impact(auth);
        assertThat(impact.path("channelCount").asInt()).isEqualTo(101);
        assertThat(impact.path("removesSource").asBoolean()).isTrue();
        assertThat(deleteDevice(auth, impact, 200).path("removedSource").asBoolean()).isTrue();
        assertThat(count("SELECT COUNT(*) FROM camera_channel WHERE source_id=?", sourceId))
                .isZero();
        assertThat(count("SELECT COUNT(*) FROM camera_stream_profile WHERE source_id=?", sourceId))
                .isZero();
        assertThat(count("SELECT COUNT(*) FROM camera_source_endpoint WHERE source_id=?", sourceId))
                .isZero();
        assertThat(count("SELECT COUNT(*) FROM camera_device WHERE id=701")).isZero();
        assertThat(count("SELECT COUNT(*) FROM camera_source WHERE id=?", sourceId)).isZero();
        assertThat(count("SELECT COUNT(*) FROM sys_operation_log WHERE action='CAMERA_DELETE'"))
                .isEqualTo(101);
    }

    @Test
    void leavesSharedConnectionAndOtherCameraInPlace() throws Exception {
        var auth = admin();
        String sourceId = device(auth, 2);
        String other = camera(auth, sourceId, "同来源的另一台").path("cameraId").asText();
        var impact = impact(auth);
        assertThat(impact.path("removesSource").asBoolean()).isFalse();
        assertThat(deleteDevice(auth, impact, 200).path("removedSource").asBoolean()).isFalse();
        assertThat(count("SELECT COUNT(*) FROM camera_channel WHERE device_id=701")).isZero();
        assertThat(count("SELECT COUNT(*) FROM camera_channel WHERE id=?", other)).isOne();
        assertThat(count("SELECT COUNT(*) FROM camera_source WHERE id=?", sourceId)).isOne();
    }

    @Test
    void leavesReusablePlatformConnectionEvenWhenAllItsChannelsAreDeleted() throws Exception {
        var auth = admin();
        String sourceId = device(auth, 2);
        jdbc.update("UPDATE camera_source SET connection_category='PLATFORM' WHERE id=?", sourceId);
        var impact = impact(auth);
        assertThat(impact.path("removesSource").asBoolean()).isFalse();
        assertThat(deleteDevice(auth, impact, 200).path("removedSource").asBoolean()).isFalse();
        assertThat(count("SELECT COUNT(*) FROM camera_channel WHERE device_id=701")).isZero();
        assertThat(count("SELECT COUNT(*) FROM camera_source WHERE id=?", sourceId)).isOne();
    }

    @Test
    void requiresConfirmationAndRejectsChangedChannelOrSharingWithoutDeletingAnything()
            throws Exception {
        var auth = admin();
        String sourceId = device(auth, 2);
        write(delete(DEVICE), auth, Map.of(), 428);
        var original = impact(auth);
        jdbc.update("UPDATE camera_channel SET version=1 WHERE id=802");
        deleteDevice(auth, original, 412);
        assertThat(count("SELECT COUNT(*) FROM camera_channel WHERE device_id=701")).isEqualTo(2);
        var revised = impact(auth);
        assertThat(revised.path("removesSource").asBoolean()).isTrue();
        camera(auth, sourceId, "确认后新增通道");
        deleteDevice(auth, revised, 412);
        assertThat(count("SELECT COUNT(*) FROM camera_channel WHERE device_id=701")).isEqualTo(2);
    }

    @Test
    void directGrantsBlockPreviewAndCommitWithoutDeletingOtherChannels() throws Exception {
        var auth = admin();
        device(auth, 2);
        var original = impact(auth);
        var user =
                write(
                                org.springframework.test.web.servlet.request.MockMvcRequestBuilders
                                        .post("/user"),
                                auth,
                                Map.of("username", "DeleteViewer"),
                                201)
                        .path("id")
                        .asText();
        jdbc.update("INSERT INTO camera_user_scope(user_id) VALUES(?)", user);
        jdbc.update("INSERT INTO camera_user_device_grant(user_id,device_id) VALUES(?,701)", user);
        assertBlocked(auth);
        deleteDevice(auth, original, 409);
        assertThat(count("SELECT COUNT(*) FROM camera_channel WHERE device_id=701")).isEqualTo(2);
    }

    @Test
    void rollsBackTheFirstChannelAndAuditWhenAWriteToTheSecondChannelFails() throws Exception {
        var auth = admin();
        String sourceId = device(auth, 2);
        var impact = impact(auth);
        jdbc.execute(
                "CREATE TABLE test_camera_delete_reference (channel_id BIGINT PRIMARY KEY REFERENCES camera_channel(id))");
        try {
            jdbc.update("INSERT INTO test_camera_delete_reference(channel_id) VALUES(802)");
            deleteDevice(auth, impact, 500);
            assertThat(count("SELECT COUNT(*) FROM camera_channel WHERE device_id=701"))
                    .isEqualTo(2);
            assertThat(count("SELECT COUNT(*) FROM camera_source WHERE id=?", sourceId)).isOne();
            assertThat(count("SELECT COUNT(*) FROM sys_operation_log WHERE action='CAMERA_DELETE'"))
                    .isZero();
        } finally {
            jdbc.execute("DROP TABLE test_camera_delete_reference");
        }
    }

    private void assertBlocked(Csrf auth) throws Exception {
        mvc.perform(get(DEVICE + "/delete-impact").session(auth.session()))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("CAMERA_REFERENCED"));
    }
}
