package com.streamfusion.platform;

import static com.streamfusion.platform.support.SecureLoginSupport.loginRequest;
import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.contains;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.streamfusion.platform.monitor.server.pojo.vo.ServerSnapshotVo;
import com.streamfusion.platform.monitor.server.service.ServerCollector;
import com.streamfusion.platform.support.IdentitySchema;
import com.streamfusion.platform.support.SecureLoginSupport;
import com.streamfusion.platform.system.auth.service.BootstrapService;
import java.time.Instant;
import java.util.List;
import javax.sql.DataSource;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

@SpringBootTest(
        properties = "spring.datasource.url=jdbc:h2:mem:admin_read;MODE=MySQL;DB_CLOSE_DELAY=-1")
@AutoConfigureMockMvc
@ActiveProfiles("it")
class AdminReadIntegrationTest extends SecureLoginSupport {
    @Autowired MockMvc mvc;
    @Autowired ObjectMapper json;
    @Autowired DataSource source;
    @Autowired BootstrapService bootstrap;
    @MockitoBean ServerCollector collector;
    private JdbcTemplate jdbc;
    private long adminId;
    private MockHttpSession session;

    @BeforeEach
    void setup() throws Exception {
        IdentitySchema.initialize(source);
        jdbc = new JdbcTemplate(source);
        adminId = bootstrap.initialize("ReadAdmin", "审计管理员", "ReadAdmin1!", null);
        MvcResult csrfResult = mvc.perform(get("/auth/csrf")).andReturn();
        JsonNode csrf = json.readTree(csrfResult.getResponse().getContentAsString()).path("data");
        session = (MockHttpSession) csrfResult.getRequest().getSession(false);
        mvc.perform(
                        loginRequest(mvc, json, session, "ReadAdmin", "ReadAdmin1!")
                                .header(
                                        csrf.path("headerName").asText(),
                                        csrf.path("token").asText()))
                .andExpect(status().isOk());
        when(collector.collect())
                .thenReturn(
                        new ServerSnapshotVo(
                                Instant.now(),
                                false,
                                "READY",
                                new ServerSnapshotVo.Host("Test OS", "test", 2, 10.0, 1000L, 500L),
                                new ServerSnapshotVo.Jvm(
                                        "21", "100", 1.0, 100, 1000, 50, 5000, Instant.now()),
                                List.of(
                                        new ServerSnapshotVo.ProjectService(
                                                "api",
                                                "Platform API",
                                                "127.0.0.1",
                                                8080,
                                                "RUNNING")),
                                "UNAVAILABLE",
                                List.of()));
    }

    @Test
    void requiresLoginAndSeparateModuleGrants() throws Exception {
        mvc.perform(get("/audit/page"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("UNAUTHORIZED"));
        mvc.perform(get("/server/status"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("UNAUTHORIZED"));
        mvc.perform(get("/api-docs/status"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("UNAUTHORIZED"));
        jdbc.update("DELETE FROM sys_role_menu WHERE menu_id IN (1006,1007,1009,1011)");
        mvc.perform(get("/audit/page").session(session)).andExpect(status().isForbidden());
        mvc.perform(get("/server/status").session(session)).andExpect(status().isForbidden());
        mvc.perform(get("/api-docs/status").session(session))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("FORBIDDEN"));
        mvc.perform(get("/user/page").session(session)).andExpect(status().isOk());
    }

    @Test
    void rawDocumentationAndAssetsRequireTheSameLiveModuleGrant() throws Exception {
        List<String> paths =
                List.of(
                        "/v3/api-docs",
                        "/v3/api-docs.yaml",
                        "/v3/api-docs/swagger-config",
                        "/swagger-ui.html",
                        "/swagger-ui/index.html",
                        "/swagger-ui/swagger-ui-bundle.js",
                        "/swagger-ui/swagger-ui.css");
        for (String path : paths) {
            mvc.perform(get(path)).andExpect(status().isUnauthorized());
            mvc.perform(head(path)).andExpect(status().isUnauthorized());
        }
        for (String path : paths) {
            mvc.perform(get(path).session(session))
                    .andExpect(status().is(path.equals("/swagger-ui.html") ? 302 : 200));
        }
        // Ordinary roles get exactly this page; the SUPER_ADMIN role name is not a bypass.
        jdbc.update(
                "INSERT INTO sys_role(id,code,name,status,version) VALUES(9101,'DOC_READER','文档查看者','ENABLED',0)");
        jdbc.update("DELETE FROM sys_user_role WHERE user_id=?", adminId);
        jdbc.update("INSERT INTO sys_user_role(user_id,role_id) VALUES(?,9101)", adminId);
        for (String path : paths) {
            mvc.perform(get(path).session(session)).andExpect(status().isForbidden());
        }
        jdbc.update(
                "INSERT INTO sys_role_menu(role_id,menu_id) SELECT 9101,id FROM sys_menu WHERE module_key='api-docs'");
        mvc.perform(get("/v3/api-docs").session(session)).andExpect(status().isOk());
        Long parentId =
                jdbc.queryForObject(
                        "SELECT parent_id FROM sys_menu WHERE module_key='api-docs'", Long.class);
        jdbc.update("UPDATE sys_menu SET enabled=FALSE WHERE id=?", parentId);
        mvc.perform(get("/v3/api-docs").session(session)).andExpect(status().isForbidden());
        jdbc.update("UPDATE sys_menu SET enabled=TRUE WHERE id=?", parentId);
        mvc.perform(get("/swagger-ui/swagger-ui-bundle.js").session(session))
                .andExpect(status().isOk());
        jdbc.update("DELETE FROM sys_role_menu WHERE role_id=9101");
        // Revoke after a successful load; cache validators must not bypass the next authorization.
        mvc.perform(
                        get("/swagger-ui/swagger-ui-bundle.js")
                                .session(session)
                                .header("If-Modified-Since", "Wed, 01 Jan 2099 00:00:00 GMT"))
                .andExpect(status().isForbidden());
        mvc.perform(get("/v3/api-docs").session(session)).andExpect(status().isForbidden());
    }

    @Test
    void documentationStatusRequiresItsPageAndEnabledAncestors() throws Exception {
        mvc.perform(get("/api-docs/status").session(session))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value("SUCCESS"))
                .andExpect(jsonPath("$.data.enabled").value(true));
        String monitor = "$.data.routes[?(@.id == '1008')]";
        mvc.perform(get("/auth/me").session(session))
                .andExpect(status().isOk())
                .andExpect(jsonPath(monitor + ".name").value(contains("监控审计")))
                .andExpect(
                        jsonPath(monitor + ".children[0].moduleKey")
                                .value(contains("monitor_overview")))
                .andExpect(
                        jsonPath(monitor + ".children[1].moduleKey").value(contains("online_user")))
                .andExpect(jsonPath(monitor + ".children[2].moduleKey").value(contains("audit")))
                .andExpect(
                        jsonPath(monitor + ".children[3].moduleKey").value(contains("diagnostics")))
                .andExpect(jsonPath(monitor + ".children[4].moduleKey").value(contains("api-docs")))
                .andExpect(
                        jsonPath(monitor + ".children[4].path")
                                .value(contains("/monitor/ApiDocs")));
        jdbc.update("UPDATE sys_menu SET enabled=FALSE WHERE id=1008");
        mvc.perform(get("/api-docs/status").session(session))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("FORBIDDEN"));
    }

    @Test
    void pagesFiltersConvertsShanghaiTimeAndSanitizesDetail() throws Exception {
        insert(
                9007199254740993L,
                adminId,
                "{\"name\":\"改名\",\"roleIds\":[\"123\"],\"password\":\"never-expose\",\"token\":\"never-expose\"}");
        mvc.perform(
                        get("/audit/page")
                                .session(session)
                                .param("user", "ReadAdmin")
                                .param("action", "EDIT")
                                .param("module", "USER")
                                .param("result", "SUCCESS")
                                .param("size", "1")
                                .param("startTime", "2025-01-02T00:00:00Z")
                                .param("endTime", "2025-01-02T00:00:01Z"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.total").value(1))
                .andExpect(jsonPath("$.data.items[0].id").value("9007199254740993"))
                .andExpect(jsonPath("$.data.items[0].createdAt").value("2025-01-02T00:00:00Z"))
                .andExpect(jsonPath("$.data.items[0].changes").doesNotExist());
        String body =
                mvc.perform(get("/audit/9007199254740993").session(session))
                        .andExpect(status().isOk())
                        .andExpect(jsonPath("$.data.changes.name").value("改名"))
                        .andExpect(jsonPath("$.data.changes.roleIds[0]").value("123"))
                        .andExpect(jsonPath("$.data.changes.password").doesNotExist())
                        .andReturn()
                        .getResponse()
                        .getContentAsString();
        assertThat(body).doesNotContain("never-expose", "clientSummary");
    }

    @Test
    void preservesDeletedActorIdentityAndRejectsInvalidQuery() throws Exception {
        insert(9007199254740994L, 999L, "{}");
        mvc.perform(get("/audit/page").session(session).param("user", "999"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.total").value(1))
                .andExpect(jsonPath("$.data.items[0].actorId").value("999"))
                .andExpect(jsonPath("$.data.items[0].username").isEmpty());
        mvc.perform(get("/audit/page").session(session).param("size", "101"))
                .andExpect(status().isBadRequest());
        mvc.perform(
                        get("/audit/page")
                                .session(session)
                                .param("startTime", "2025-01-03T00:00:00Z")
                                .param("endTime", "2025-01-02T00:00:00Z"))
                .andExpect(status().isBadRequest());
        mvc.perform(get("/audit/page").session(session).param("result", "ALL"))
                .andExpect(status().isBadRequest());
        mvc.perform(get("/audit/page").session(session).param("traceId", "partial-trace"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_ERROR"));
        mvc.perform(get("/audit/999999").session(session)).andExpect(status().isNotFound());
        jdbc.update("UPDATE sys_menu SET enabled=FALSE WHERE id=1001");
        mvc.perform(get("/audit/page").session(session)).andExpect(status().isOk());
        jdbc.update("UPDATE sys_menu SET enabled=FALSE WHERE id=1008");
        mvc.perform(get("/audit/page").session(session)).andExpect(status().isForbidden());
    }

    @Test
    void asyncServerResponsePreservesRequestTraceAndSafeMetricFields() throws Exception {
        MvcResult pending =
                mvc.perform(get("/server/status").session(session))
                        .andExpect(request().asyncStarted())
                        .andReturn();
        String trace = pending.getResponse().getHeader("X-Trace-Id");
        mvc.perform(asyncDispatch(pending))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.traceId").value(trace))
                .andExpect(jsonPath("$.data.state").value("READY"))
                .andExpect(jsonPath("$.data.services[0].port").value(8080))
                .andExpect(jsonPath("$.data.jvm.commandLine").doesNotExist())
                .andExpect(jsonPath("$.data.jvm.environment").doesNotExist());
    }

    @Test
    void asyncServerCompletionStillRejectsARevokedModule() throws Exception {
        MvcResult pending =
                mvc.perform(get("/server/status").session(session))
                        .andExpect(request().asyncStarted())
                        .andReturn();
        jdbc.update("DELETE FROM sys_role_menu WHERE menu_id IN (1007,1011)");
        mvc.perform(asyncDispatch(pending))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("FORBIDDEN"));
    }

    private void insert(long id, long actor, String changes) {
        jdbc.update(
                "INSERT INTO sys_operation_log(id,actor_id,target_type,target_id,action,result,changes,source_ip,created_at) VALUES(?,?,'USER',?,'EDIT','SUCCESS',?,'127.0.0.1',TIMESTAMP '2025-01-02 08:00:00')",
                id,
                actor,
                actor,
                changes);
    }
}
