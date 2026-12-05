package com.streamfusion.platform;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.streamfusion.platform.support.CameraTestSupport;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;

class OnlineUserAndHomeIntegrationTest extends CameraTestSupport {

    @Test
    void disabledPageAncestorsExcludeSuperAdminSummarySections() throws Exception {
        var admin = admin();
        jdbc.update("UPDATE sys_menu SET enabled=FALSE WHERE type='DIRECTORY'");
        var summary = read("/home/summary", admin);
        for (String section : List.of("camera", "preview", "onlineUsers")) {
            assertThat(summary.path(section).path("status").asText()).isEqualTo("DENIED");
        }
    }

    @Test
    void supportsHomeSummaryTrimmingAndOnlineUserForceLogoutWorkflow() throws Exception {
        Csrf admin = admin();
        String adminId = read("/auth/me", admin).path("user").path("id").asText();

        String worker1Id =
                write(
                                post("/user"),
                                admin,
                                Map.of("username", "OnlineOne", "departmentIds", List.of("2002")),
                                201)
                        .path("id")
                        .asText();
        String worker2Id =
                write(post("/user"), admin, Map.of("username", "OnlineTwo"), 201)
                        .path("id")
                        .asText();
        jdbc.update(
                "UPDATE sys_user SET status=1,must_change_password=FALSE WHERE id IN (?,?)",
                Long.parseLong(worker1Id),
                Long.parseLong(worker2Id));

        Csrf worker1 = login("OnlineOne", "Initial1!");
        Csrf worker2 = login("OnlineTwo", "Initial1!");

        // Ordinary user with zero page modules can still load /home/summary with DENIED sections,
        // while /monitor/online-users/page stays forbidden.
        var workerHome = read("/home/summary", worker1);
        assertThat(workerHome.path("platform").path("status").asText()).isEqualTo("UP");
        assertThat(workerHome.path("camera").path("status").asText()).isEqualTo("DENIED");
        assertThat(workerHome.path("preview").path("status").asText()).isEqualTo("DENIED");
        assertThat(workerHome.path("onlineUsers").path("status").asText()).isEqualTo("DENIED");
        mvc.perform(get("/monitor/online-users/page").session(worker1.session()))
                .andExpect(status().isForbidden());

        // Super admin receives aggregated summary and all 3 active sessions.
        var adminHome = read("/home/summary", admin);
        assertThat(adminHome.path("platform").path("status").asText()).isEqualTo("UP");
        assertThat(adminHome.path("camera").path("status").asText()).isEqualTo("READY");
        assertThat(adminHome.path("preview").path("status").asText()).isEqualTo("READY");
        assertThat(adminHome.path("onlineUsers").path("status").asText()).isEqualTo("READY");
        assertThat(adminHome.path("onlineUsers").path("data").path("onlineCount").asLong())
                .isEqualTo(3L);

        var onlinePage = read("/monitor/online-users/page?page=1&size=20", admin);
        assertThat(onlinePage.path("total").asLong()).isEqualTo(3L);
        boolean foundWorkerOneDept = false;
        for (var item : onlinePage.path("items")) {
            String uid = item.path("userId").asText();
            if (uid.equals(adminId)) {
                assertThat(item.path("isCurrentUser").asBoolean()).isTrue();
                assertThat(item.path("canForceLogout").asBoolean()).isFalse();
            } else if (uid.equals(worker1Id)) {
                assertThat(item.path("canForceLogout").asBoolean()).isTrue();
                assertThat(item.path("departments").get(0).path("name").asText()).isEqualTo("研发部门");
                foundWorkerOneDept = true;
            }
        }
        assertThat(foundWorkerOneDept).isTrue();

        // Self / super-admin force logout is blocked.
        mvc.perform(
                        post("/monitor/online-users/" + adminId + "/force-logout")
                                .session(admin.session())
                                .header(admin.header(), admin.token())
                                .header(HttpHeaders.IF_MATCH, "\"0\""))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("PROTECTED_ACCOUNT"));

        // Single force logout terminates OnlineOne session immediately.
        mvc.perform(
                        post("/monitor/online-users/" + worker1Id + "/force-logout")
                                .session(admin.session())
                                .header(admin.header(), admin.token())
                                .header(HttpHeaders.IF_MATCH, "\"0\""))
                .andExpect(status().isOk());

        mvc.perform(get("/home/summary").session(worker1.session()))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("SESSION_FORCED_LOGOUT"));

        // Batch force logout returns per-item outcomes for mixed protected and ordinary targets.
        var batch =
                write(
                        post("/monitor/online-users/batch-force-logout"),
                        admin,
                        Map.of(
                                "items",
                                List.of(
                                        Map.of("userId", adminId, "version", "0"),
                                        Map.of("userId", worker2Id, "version", "0"))),
                        200);
        assertThat(batch.path("succeededUserIds").get(0).asText()).isEqualTo(worker2Id);
        assertThat(batch.path("failedItems").get(0).path("code").asText())
                .isEqualTo("PROTECTED_ACCOUNT");

        var afterBatch = read("/monitor/online-users/page?page=1&size=20", admin);
        assertThat(afterBatch.path("total").asLong()).isEqualTo(1L);
    }
}
