package com.streamfusion.platform.system.watermark;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import com.streamfusion.platform.support.CameraTestSupport;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

class WatermarkIntegrationTest extends CameraTestSupport {
    @Autowired private WatermarkPolicyService policyService;

    @AfterEach
    void clearCache() {
        policyService.invalidateCache();
    }

    @Test
    void policyControlsDisplayAndEnforcesPermissionsAndConcurrency() throws Exception {
        var admin = admin();
        var identity = read("/auth/me", admin);
        assertThat(identity.path("isSuperAdmin").asBoolean()).isTrue();
        assertThat(identity.path("modules"))
                .anyMatch(module -> "watermark".equals(module.asText()));
        assertThat(identity.path("routes").findValuesAsText("componentKey"))
                .contains("/system/Security");
        assertThat(identity.path("routes").findValuesAsText("name")).contains("安全设置");

        var session = "/auth/session?watermark=true";
        assertThat(read("/auth/session", admin).isNull()).isTrue();
        assertThat(read(session, admin).path("text").asText())
                .isEqualTo("CameraAdmin · 127.0.0.xxx");

        var full = Map.of("visible", true, "fullIp", true, "version", "0");
        write(put("/watermark/policy"), admin, full, 200);
        // Save refreshes cache immediately so subsequent session check sees full IP.
        assertThat(read(session, admin).path("text").asText()).isEqualTo("CameraAdmin · 127.0.0.1");

        mvc.perform(
                        put("/watermark/policy")
                                .session(admin.session())
                                .header(admin.header(), admin.token())
                                .contentType("application/json")
                                .content(json.writeValueAsBytes(full)))
                .andExpect(jsonPath("$.code").value("VERSION_CONFLICT"));

        write(
                put("/watermark/policy"),
                admin,
                Map.of("visible", false, "fullIp", false, "version", "1"),
                200);
        assertThat(read(session, admin).path("text").asText()).isEmpty();

        assertThat(
                        jdbc.queryForObject(
                                "SELECT COUNT(*) FROM sys_operation_log WHERE action='WATERMARK_UPDATE'",
                                Integer.class))
                .isEqualTo(2);

        var workerId =
                write(post("/user"), admin, Map.of("username", "WatermarkReader"), 201)
                        .path("id")
                        .asText();
        jdbc.update("UPDATE sys_user SET status=1,must_change_password=FALSE WHERE id=?", workerId);
        jdbc.update(
                "INSERT INTO sys_role(id,code,name,status) VALUES(8901,'WM_VIEW','测试','ENABLED')");
        jdbc.update("INSERT INTO sys_user_role(user_id,role_id) VALUES(?,8901)", workerId);
        jdbc.update("INSERT INTO sys_role_menu(role_id,menu_id) VALUES(8901,1015),(8901,1105)");
        var worker = login("WatermarkReader", "Initial1!");
        mvc.perform(get("/watermark/policy").session(worker.session()))
                .andExpect(status().isForbidden());
        write(put("/watermark/policy"), worker, full, 403);
    }

    @Test
    void masksIpv6AndFallsBackSafelyOnMalformedIp() {
        var masked = new WatermarkPolicyService.Policy(true, false, "7");
        assertThat(WatermarkPolicyService.display(masked, "worker", "2001:db8:0:1:2:3:4:5").text())
                .isEqualTo("worker · 2001:db8:0:1:…");
        assertThat(WatermarkPolicyService.display(masked, "worker", null).text())
                .isEqualTo("worker · 未知IP");
        assertThat(WatermarkPolicyService.display(masked, "worker", "192.168.1.10:8080").text())
                .isEqualTo("worker · 未知IP");
        assertThat(WatermarkPolicyService.display(masked, "worker", "fe80::1%eth0").text())
                .isEqualTo("worker · 未知IP");
    }
}
