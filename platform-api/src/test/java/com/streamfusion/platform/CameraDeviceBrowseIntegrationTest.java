package com.streamfusion.platform;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;

import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.streamfusion.platform.camera.device.mapper.CameraChannelMapper;
import com.streamfusion.platform.camera.scope.CameraAccessService.Visibility;
import com.streamfusion.platform.camera.source.CameraCryptoService;
import com.streamfusion.platform.support.CameraTestSupport;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

class CameraDeviceBrowseIntegrationTest extends CameraTestSupport {
    @Autowired CameraChannelMapper channels;
    @Autowired com.streamfusion.platform.camera.device.mapper.CameraDeviceMapper devices;
    @Autowired CameraCryptoService crypto;

    @Test
    void projectsAddressWithoutDuplicatingDevicesAndDistinguishesPlatformEndpoints()
            throws Exception {
        var auth = admin();
        String sourceId = source(auth).path("sourceId").asText();
        var camera = camera(auth, sourceId, "地址通道");
        String id = camera.path("cameraId").asText();
        var credential =
                crypto.encrypt(
                        "camera_source_credential/" + sourceId + "/PLATFORM_HTTP",
                        Map.of("appKey", "fixture-key", "appSecret", "fixture-secret"),
                        8192);
        jdbc.update(
                "INSERT INTO camera_source_credential(id,source_id,purpose,secret_ciphertext,secret_nonce,secret_tag,encryption_key_id,created_at,updated_at) VALUES(99000,?,'PLATFORM_HTTP',?,?,?,?,CURRENT_TIMESTAMP,CURRENT_TIMESTAMP)",
                Long.valueOf(sourceId),
                credential.ciphertext(),
                credential.nonce(),
                credential.tag(),
                credential.keyId());
        jdbc.update(
                "INSERT INTO camera_source_endpoint(id,source_id,purpose,scheme,host,port,base_path,auth_mode,credential_id,tls_policy,created_at,updated_at) VALUES(99001,?,'PLATFORM_HTTP','https','platform.example',443,'/artemis','DRIVER_NEGOTIATED',99000,'SYSTEM_CA',CURRENT_TIMESTAMP,CURRENT_TIMESTAMP)",
                Long.valueOf(sourceId));
        var device = read("/camera-devices/page", auth);
        assertThat(device.path("total").asInt()).isOne();
        var address = device.path("items").get(0).path("accessAddress");
        assertThat(address.path("kind").asText()).isEqualTo("RTSP");
        assertThat(address.path("host").asText()).isEqualTo("10.0.1.5");
        assertThat(address.path("port").asInt()).isEqualTo(554);
        assertThat(read("/cameras/" + id, auth).path("accessAddress")).isEqualTo(address);
        assertThat(
                        read("/camera-devices/" + deviceOfChannel(id) + "/channels", auth)
                                .path("items")
                                .get(0)
                                .path("accessAddress"))
                .isEqualTo(address);
        assertThat(
                        read("/camera-status/devices?layer=MEDIA", auth)
                                .path("items")
                                .get(0)
                                .path("accessAddress"))
                .isEqualTo(address);
        jdbc.update(
                "UPDATE camera_source SET connection_category='PLATFORM',adapter_type='HIK_PLATFORM' WHERE id=?",
                Long.valueOf(sourceId));
        var platform =
                read("/camera-devices/page", auth).path("items").get(0).path("accessAddress");
        assertThat(platform.path("kind").asText()).isEqualTo("PLATFORM");
        assertThat(platform.path("host").asText()).isEqualTo("platform.example");
        assertThat(platform.path("port").asInt()).isEqualTo(443);
        jdbc.update(
                "UPDATE camera_source SET connection_category='DEVICE',adapter_type='ONVIF' WHERE id=?",
                Long.valueOf(sourceId));
        jdbc.update(
                "INSERT INTO camera_source_endpoint(id,source_id,purpose,scheme,host,port,base_path,auth_mode,tls_policy,created_at,updated_at) VALUES(99002,?,'ONVIF','http','10.0.2.8',80,'/onvif/device_service','NONE','SYSTEM_CA',CURRENT_TIMESTAMP,CURRENT_TIMESTAMP)",
                Long.valueOf(sourceId));
        var deviceAddress =
                read("/camera-devices/page", auth).path("items").get(0).path("accessAddress");
        assertThat(deviceAddress.path("host").asText()).isEqualTo("10.0.2.8");
        jdbc.update(
                "UPDATE camera_source SET connection_category='PLATFORM',adapter_type='HIK_PLATFORM' WHERE id=?",
                Long.valueOf(sourceId));
        jdbc.update(
                "DELETE FROM camera_source_endpoint WHERE source_id=? AND purpose='PLATFORM_HTTP'",
                Long.valueOf(sourceId));
        assertThat(
                        read("/camera-devices/page", auth)
                                .path("items")
                                .get(0)
                                .path("accessAddress")
                                .isNull())
                .isTrue();
    }

    @Test
    void paginatesDevicesWithoutSplittingChannelsAndKeepsManualDevicesIndependent()
            throws Exception {
        var auth = admin();
        String source = source(auth).path("sourceId").asText();
        String a = camera(auth, source, "A通道1").path("cameraId").asText();
        String b = camera(auth, source, "A通道2").path("cameraId").asText();
        String c = camera(auth, source, "B通道1").path("cameraId").asText();
        String orphan = camera(auth, source, "尚未识别").path("cameraId").asText();
        device(source, 701, "设备A");
        device(source, 702, "设备B");
        jdbc.update("UPDATE camera_channel SET device_id=701 WHERE id IN (?,?)", a, b);
        jdbc.update("UPDATE camera_channel SET device_id=702 WHERE id=?", c);
        var page = read("/camera-devices/page?size=1", auth);
        // Moving a channel preserves its previous device archive.
        assertThat(page.path("total").asInt()).isEqualTo(6);
        assertThat(page.path("items")).hasSize(1);
        var children = read("/camera-devices/701/channels?size=1", auth);
        assertThat(children.path("total").asInt()).isEqualTo(2);
        assertThat(children.path("items")).hasSize(1);
        assertThat(
                        read("/camera-devices/701/channels?size=1&page=2", auth)
                                .path("items")
                                .get(0)
                                .path("channelId")
                                .asText())
                .isEqualTo(b);
        assertThat(
                        read("/camera-devices/page?name=设备A", auth)
                                .path("items")
                                .get(0)
                                .path("channelCount")
                                .asInt())
                .isEqualTo(2);
        assertThat(
                        read("/camera-devices/" + deviceOfChannel(orphan) + "/channels", auth)
                                .path("total")
                                .asInt())
                .isOne();
        mvc.perform(get("/camera-devices/999/channels").session(auth.session()))
                .andExpect(
                        org.springframework.test.web.servlet.result.MockMvcResultMatchers.status()
                                .isNotFound());

        long allowedGroup =
                Long.parseLong(
                        write(post("/camera-groups"), auth, Map.of("name", "授权区域"), 201)
                                .path("groupId")
                                .asText());
        long otherGroup =
                Long.parseLong(
                        write(post("/camera-groups"), auth, Map.of("name", "其他区域"), 201)
                                .path("groupId")
                                .asText());
        setChannelPlacement(a, allowedGroup, "ENABLED");
        setChannelPlacement(b, allowedGroup, "ENABLED");
        setChannelPlacement(c, otherGroup, "ENABLED");
        var filter = new CameraChannelMapper.Filter(null, null, null, null, null);
        var visibility = new Visibility(false, 999, List.of(allowedGroup));
        var visible = devices.pageVisibleDevices(new Page<>(1, 20), filter, visibility);
        assertThat(visible.getTotal()).isOne();
        assertThat(visible.getRecords().getFirst().getChannelCount()).isEqualTo(2);
        assertThat(
                        channels.pageDeviceChannels(new Page<>(1, 20), 701L, filter, visibility)
                                .getRecords())
                .extracting(row -> row.getId().toString())
                .containsExactly(a, b);
        assertThat(
                        channels.pageDeviceChannels(new Page<>(1, 20), 702L, filter, visibility)
                                .getTotal())
                .isZero();
    }

    @Test
    void derivesLegacyStreamRolesWithoutRewritingIdentityOrOverridingManualChoices()
            throws Exception {
        var auth = admin();
        String source = source(auth).path("sourceId").asText();
        String channel = camera(auth, source, "通道").path("cameraId").asText();
        jdbc.update(
                "UPDATE camera_stream_profile SET usage_hint='UNKNOWN',usage_origin='UNKNOWN',source_label='MediaProfile_Channel2_MainStream' WHERE channel_id=?",
                channel);
        var profile = read("/cameras/" + channel, auth).path("profiles").get(0);
        assertThat(profile.path("usageHint").asText()).isEqualTo("UNKNOWN");
        assertThat(profile.path("classification").path("usageHint").asText()).isEqualTo("MAIN");
        assertThat(profile.path("classification").path("origin").asText()).isEqualTo("NAME_RULE");
        String id = profile.path("streamProfileId").asText();
        var updated =
                write(
                        put("/cameras/" + channel + "/profiles/" + id),
                        auth,
                        Map.of("version", "0", "usageHint", "SUB"),
                        200);
        assertThat(updated.path("classification").path("usageHint").asText()).isEqualTo("SUB");
        assertThat(updated.path("classification").path("origin").asText()).isEqualTo("MANUAL");
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM camera_channel", Integer.class))
                .isOne();
    }

    private void device(String source, long id, String name) {
        jdbc.update(
                "INSERT INTO camera_device(id,source_name,device_type,version,created_at,updated_at) VALUES(?,?,'IPC',0,CURRENT_TIMESTAMP,CURRENT_TIMESTAMP)",
                id,
                name);
        jdbc.update(
                "INSERT INTO camera_device_source(source_id,external_device_key,device_id) VALUES(?,?,?)",
                Long.valueOf(source),
                "device-" + id,
                id);
    }
}
