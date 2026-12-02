package com.streamfusion.platform;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.streamfusion.platform.support.IdentitySchema;
import com.streamfusion.platform.support.SecureLoginSupport;
import com.streamfusion.platform.system.auth.service.BootstrapService;
import com.streamfusion.platform.system.auth.service.PasswordService;
import java.time.LocalDateTime;
import javax.sql.DataSource;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;

@SpringBootTest(
        properties = {
            "spring.datasource.url=jdbc:h2:mem:monitor_overview_it;MODE=MySQL;DB_CLOSE_DELAY=-1",
            "platform.auth.initial-password=Initial1!"
        })
@AutoConfigureMockMvc
@ActiveProfiles("it")
class MonitorOverviewIntegrationTest extends SecureLoginSupport {
    @Autowired MockMvc mvc;
    @Autowired ObjectMapper json;
    @Autowired DataSource source;
    @Autowired BootstrapService bootstrap;
    @Autowired PasswordService passwords;
    private JdbcTemplate jdbc;

    @BeforeEach
    void reset() throws Exception {
        IdentitySchema.initialize(source);
        jdbc = new JdbcTemplate(source);
    }

    @Test
    void superAdminReceivesAllSectionsAndValidatesDaysParameter() throws Exception {
        bootstrap.initialize("OverviewAdmin", "总览超管", "AdminPass1!", 2002L);
        MockHttpSession session = login("OverviewAdmin", "AdminPass1!");

        var result =
                mvc.perform(get("/monitor/overview").param("days", "14").session(session))
                        .andExpect(status().isOk())
                        .andExpect(jsonPath("$.code").value("SUCCESS"))
                        .andExpect(jsonPath("$.data.trendDays").value(14))
                        .andExpect(jsonPath("$.data.system.authorized").value(true))
                        .andExpect(jsonPath("$.data.preview.authorized").value(true))
                        .andExpect(
                                jsonPath("$.data.preview.data.nodeDetailsAuthorized").value(true))
                        .andExpect(jsonPath("$.data.storage.authorized").value(true))
                        .andExpect(jsonPath("$.data.camera.authorized").value(true))
                        .andExpect(jsonPath("$.data.camera.data.scopedToUser").value(false))
                        .andExpect(jsonPath("$.data.operations.authorized").value(true))
                        .andExpect(jsonPath("$.data.operations.data.dailyTrend.length()").value(14))
                        .andExpect(jsonPath("$.data.operations.data.securityAlertCount").isNumber())
                        .andExpect(jsonPath("$.data.governance.authorized").value(true))
                        .andExpect(jsonPath("$.data.governance.data.users.total").value(1))
                        .andExpect(jsonPath("$.data.governance.data.departmentCount").value(3))
                        .andExpect(
                                jsonPath("$.data.governance.data.permissions.enabledPageCount")
                                        .value(17))
                        .andReturn();

        JsonNode data = json.readTree(result.getResponse().getContentAsByteArray()).path("data");
        assertThat(data.path("overallStatus").asText()).isIn("HEALTHY", "DEGRADED");

        mvc.perform(get("/monitor/overview").param("days", "30").session(session))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_ERROR"));
    }

    @Test
    void deniesOverviewWithoutMonitorOverviewModuleAndTrimsSectionsBySubModuleAccess()
            throws Exception {
        bootstrap.initialize("RootAdmin", "超管", "AdminPass1!", 2002L);
        createNormalUser(7101L, "NoOverviewUser", "UserPass1!");
        createRoleWithMenus(8101L, "CAMERA_ONLY", 1101L);
        jdbc.update("INSERT INTO sys_user_role(user_id, role_id) VALUES (?, ?)", 7101L, 8101L);

        MockHttpSession deniedSession = login("NoOverviewUser", "UserPass1!");
        mvc.perform(get("/monitor/overview").session(deniedSession))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("FORBIDDEN"));

        createNormalUser(7102L, "CameraOverviewUser", "UserPass1!");
        createRoleWithMenus(8102L, "OVERVIEW_CAMERA", 1014L, 1101L);
        jdbc.update("INSERT INTO sys_user_role(user_id, role_id) VALUES (?, ?)", 7102L, 8102L);

        MockHttpSession cameraSession = login("CameraOverviewUser", "UserPass1!");
        mvc.perform(get("/monitor/overview").session(cameraSession))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.system.authorized").value(false))
                .andExpect(jsonPath("$.data.system.status").value("DENIED"))
                .andExpect(jsonPath("$.data.system.data").isEmpty())
                .andExpect(jsonPath("$.data.storage.authorized").value(false))
                .andExpect(jsonPath("$.data.operations.authorized").value(false))
                .andExpect(jsonPath("$.data.governance.authorized").value(false))
                .andExpect(jsonPath("$.data.camera.authorized").value(true))
                .andExpect(jsonPath("$.data.camera.data.scopedToUser").value(true))
                .andExpect(jsonPath("$.data.preview.authorized").value(true))
                .andExpect(jsonPath("$.data.preview.data.nodeDetailsAuthorized").value(false))
                .andExpect(jsonPath("$.data.preview.data.nodeSummary").isEmpty());

        createNormalUser(7103L, "AuditOverviewUser", "UserPass1!");
        createRoleWithMenus(8103L, "OVERVIEW_AUDIT", 1014L, 1006L);
        jdbc.update("INSERT INTO sys_user_role(user_id, role_id) VALUES (?, ?)", 7103L, 8103L);

        MockHttpSession auditSession = login("AuditOverviewUser", "UserPass1!");
        mvc.perform(get("/monitor/overview").session(auditSession))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.operations.authorized").value(true))
                .andExpect(jsonPath("$.data.operations.data.securityAlertCount").isEmpty())
                .andExpect(jsonPath("$.data.governance.authorized").value(true))
                .andExpect(jsonPath("$.data.governance.data.users").isEmpty())
                .andExpect(jsonPath("$.data.governance.data.permissions").isEmpty())
                .andExpect(jsonPath("$.data.governance.data.onlineUsers").isNotEmpty());
    }

    private void createNormalUser(long id, String username, String password) {
        LocalDateTime now = LocalDateTime.now();
        jdbc.update(
                "INSERT INTO sys_user(id, username, nickname, password, status, gender, must_change_password, session_version, version, created_at, updated_at)"
                        + " VALUES (?, ?, ?, ?, 1, 0, FALSE, 1, 0, ?, ?)",
                id,
                username,
                username,
                passwords.encode(password),
                now,
                now);
    }

    private void createRoleWithMenus(long roleId, String code, long... menuIds) {
        LocalDateTime now = LocalDateTime.now();
        jdbc.update(
                "INSERT INTO sys_role(id, code, name, status, version, created_at, updated_at)"
                        + " VALUES (?, ?, ?, 'ENABLED', 0, ?, ?)",
                roleId,
                code,
                code,
                now,
                now);
        for (long menuId : menuIds) {
            jdbc.update(
                    "INSERT INTO sys_role_menu(role_id, menu_id) VALUES (?, ?)", roleId, menuId);
        }
    }

    private MockHttpSession login(String username, String password) throws Exception {
        var csrfRes = mvc.perform(get("/auth/csrf")).andExpect(status().isOk()).andReturn();
        JsonNode csrfData = json.readTree(csrfRes.getResponse().getContentAsString()).path("data");
        MockHttpSession anonymous = (MockHttpSession) csrfRes.getRequest().getSession(false);
        var result =
                mvc.perform(
                                loginRequest(mvc, json, anonymous, username, password)
                                        .header(
                                                csrfData.path("headerName").asText(),
                                                csrfData.path("token").asText()))
                        .andExpect(status().isOk())
                        .andReturn();
        return (MockHttpSession) result.getRequest().getSession(false);
    }
}
