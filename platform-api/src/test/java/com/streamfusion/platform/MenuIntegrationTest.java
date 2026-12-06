package com.streamfusion.platform;

import static com.streamfusion.platform.support.SecureLoginSupport.loginRequest;
import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.contains;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.streamfusion.platform.common.response.R;
import com.streamfusion.platform.common.security.ModuleAccess;
import com.streamfusion.platform.support.IdentitySchema;
import com.streamfusion.platform.support.SecureLoginSupport;
import com.streamfusion.platform.system.access.service.AccessService;
import com.streamfusion.platform.system.auth.service.BootstrapService;
import java.util.List;
import javax.sql.DataSource;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Profile;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RestController;

@SpringBootTest(
        properties = {
            "spring.datasource.url=jdbc:h2:mem:menu_integration;MODE=MySQL;DB_CLOSE_DELAY=-1",
            "platform.auth.initial-password=Initial1!"
        })
@AutoConfigureMockMvc
@ActiveProfiles({"it", "dynamic-module-test"})
@Import({MenuIntegrationTest.ExampleEndpoints.class, MenuIntegrationTest.UndeclaredEndpoints.class})
class MenuIntegrationTest extends SecureLoginSupport {
    @Autowired MockMvc mvc;
    @Autowired ObjectMapper json;
    @Autowired DataSource source;
    @Autowired BootstrapService bootstrap;
    @Autowired AccessService access;
    private JdbcTemplate jdbc;

    @BeforeEach
    void reset() throws Exception {
        IdentitySchema.initialize(source);
        jdbc = new JdbcTemplate(source);
    }

    @Test
    void createsFiltersUpdatesAndDeletesARealTreeWithOneCommonResponse() throws Exception {
        Csrf auth = admin();
        JsonNode root =
                create(
                        auth,
                        """
                        {"name":"测试管理","type":"DIRECTORY","icon":"settings", "sortOrder":0,"visible":true,"enabled":true}
                        """);
        String rootId = root.path("id").asText();
        assertThat(root.has("page")).isFalse();
        assertThat(root.path("children").size()).isZero();

        JsonNode page =
                create(
                        auth,
                        """
                        {"parentId":"%s","name":"测试用户页","type":"PAGE","routeName":"TestUsers","path":"/test/users","componentKey":"/system/User","moduleKey":"user","sortOrder":1,"visible":true,"enabled":true}
                        """
                                .formatted(rootId));
        String pageId = page.path("id").asText();
        assertThat(page.has("children")).isFalse();
        assertThat(page.path("page").path("moduleKey").asText()).isEqualTo("user");
        assertThat(
                        jdbc.queryForObject(
                                "SELECT COUNT(*) FROM sys_role_menu WHERE menu_id=?",
                                Integer.class,
                                Long.parseLong(pageId)))
                .isEqualTo(1);
        mvc.perform(get("/auth/me").session(auth.session()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.routes[1].children[0].path").value("/test/users"))
                .andExpect(jsonPath("$.data.routes[1].children[0].version").doesNotExist())
                .andExpect(jsonPath("$.data.routes[1].children[0].moduleKey").value("user"));

        mvc.perform(get("/menus").session(auth.session()).param("name", "用户"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value("SUCCESS"))
                .andExpect(jsonPath("$.data[0].name").value("测试管理"))
                .andExpect(jsonPath("$.data[0].children[0].page.path").value("/test/users"));
        mvc.perform(get("/menus").session(auth.session()).param("type", "PAGE"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data[1].children.length()").value(1));

        mvc.perform(
                        put("/menus/" + pageId)
                                .session(auth.session())
                                .header(auth.header(), auth.token())
                                .contentType("application/json")
                                .content(
                                        """
                                        {"parentId":"%s","name":"测试用户账号","type":"PAGE","routeName":"TestUsers","path":"/test/users","componentKey":"/system/User","moduleKey":"user","sortOrder":2,"visible":false,"enabled":true,"version":"0"}
                                        """
                                                .formatted(rootId)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.version").value("1"))
                .andExpect(jsonPath("$.data.visible").value(false));
        mvc.perform(get("/auth/me").session(auth.session()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.routes[1].children[0].visible").value(false));
        mvc.perform(
                        put("/menus/" + pageId)
                                .session(auth.session())
                                .header(auth.header(), auth.token())
                                .contentType("application/json")
                                .content(
                                        """
                                        {"parentId":"%s","name":"过期编辑","type":"PAGE","routeName":"TestUsers","path":"/test/users","componentKey":"/system/User","moduleKey":"user","sortOrder":2,"visible":true,"enabled":true,"version":"0"}
                                        """
                                                .formatted(rootId)))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("VERSION_CONFLICT"));
        mvc.perform(
                        delete("/menus/" + rootId)
                                .session(auth.session())
                                .header(auth.header(), auth.token())
                                .header("If-Match", "\"0\""))
                .andExpect(status().isConflict());
        mvc.perform(
                        delete("/menus/" + pageId)
                                .session(auth.session())
                                .header(auth.header(), auth.token()))
                .andExpect(status().isPreconditionRequired());
        mvc.perform(
                        delete("/menus/" + pageId)
                                .session(auth.session())
                                .header(auth.header(), auth.token())
                                .header("If-Match", "\"0\""))
                .andExpect(status().isPreconditionFailed());
        mvc.perform(
                        delete("/menus/" + pageId)
                                .session(auth.session())
                                .header(auth.header(), auth.token())
                                .header("If-Match", "\"1\""))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data").isEmpty());
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM sys_role_menu", Integer.class))
                .isEqualTo(23);
        mvc.perform(get("/auth/me").session(auth.session()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.routes.length()").value(6));
        assertThat(
                        jdbc.queryForObject(
                                "SELECT COUNT(*) FROM sys_operation_log WHERE target_type='MENU' AND result='SUCCESS'",
                                Integer.class))
                .isEqualTo(4);
    }

    @Test
    void validatesPageShapeAndRequiresMenuModuleAtRequestBoundary() throws Exception {
        int initialMenuCount = jdbc.queryForObject("SELECT COUNT(*) FROM sys_menu", Integer.class);
        Csrf auth = admin();
        mvc.perform(
                        post("/menus")
                                .session(auth.session())
                                .header(auth.header(), auth.token())
                                .contentType("application/json")
                                .content(
                                        """
                                        {"name":"坏页面","type":"PAGE","routeName":"BadPage","path":"https://outside.test","componentKey":"/system/User","moduleKey":"user","sortOrder":0,"visible":true,"enabled":true}
                                        """))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_ERROR"));
        mvc.perform(
                        post("/menus")
                                .session(auth.session())
                                .header(auth.header(), auth.token())
                                .contentType("application/json")
                                .content(
                                        """
                                        {"name":"未知模块","type":"PAGE","routeName":"UnknownPage","path":"/unknown","componentKey":"/system/User","moduleKey":"unknown","sortOrder":0,"visible":true,"enabled":true}
                                        """))
                .andExpect(status().isBadRequest());
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM sys_menu", Integer.class))
                .isEqualTo(initialMenuCount);

        jdbc.update("DELETE FROM sys_role_menu WHERE role_id=1 AND menu_id=1004");
        mvc.perform(get("/menus").session(auth.session()))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("FORBIDDEN"));
        mvc.perform(get("/user/page").session(auth.session())).andExpect(status().isOk());
    }

    @Test
    void newControllerModuleNeedsOnlyItsDeclarationAndPageGrant() throws Exception {
        Csrf auth = admin();
        mvc.perform(get("/example/probe"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("UNAUTHORIZED"))
                .andExpect(jsonPath("$.msg").exists());
        mvc.perform(post("/example/probe").session(auth.session()))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("CSRF_INVALID"));
        mvc.perform(get("/example/probe").session(auth.session()))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("FORBIDDEN"))
                .andExpect(jsonPath("$.msg").exists());
        JsonNode page =
                create(
                        auth,
                        """
                {"name":"示例功能","type":"PAGE","routeName":"example","path":"/example/manage","sortOrder":1,"visible":true,"enabled":true}
                """);
        assertThat(page.path("page").path("componentKey").asText()).isEqualTo("/example/manage");
        assertThat(page.path("page").path("moduleKey").asText()).isEqualTo("example");
        assertThat(
                        jdbc.queryForObject(
                                "SELECT COUNT(*) FROM sys_role_menu WHERE role_id=1 AND menu_id=?",
                                Integer.class,
                                Long.parseLong(page.path("id").asText())))
                .isEqualTo(1);
        mvc.perform(get("/example/probe").session(auth.session()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data").value("example"));
        mvc.perform(get("/dynamic/undeclared").session(auth.session()))
                .andExpect(status().isForbidden());
        mvc.perform(get("/auth/me").session(auth.session()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.routes[1].componentKey").value("/example/manage"))
                .andExpect(jsonPath("$.data.routes[1].moduleKey").value("example"));
        jdbc.update(
                "DELETE FROM sys_role_menu WHERE role_id=1 AND menu_id=?",
                Long.parseLong(page.path("id").asText()));
        mvc.perform(get("/example/probe").session(auth.session()))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("FORBIDDEN"));
        mvc.perform(get("/auth/me").session(auth.session()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.routes.length()").value(6))
                .andExpect(jsonPath("$.data.modules.length()").value(19));
    }

    @Test
    void databasePageWithoutRegisteredControllerIsExcludedFromRoutesAndModuleAccess()
            throws Exception {
        Csrf auth = admin();
        long userId =
                jdbc.queryForObject("SELECT id FROM sys_user WHERE username='Admin01'", Long.class);
        jdbc.update(
                "INSERT INTO sys_menu(id,name,type,sort_order) VALUES (9001,'未来模块目录','DIRECTORY',10)");
        jdbc.update(
                """
                INSERT INTO sys_menu(id,parent_id,name,type,route_name,path,component_key,module_key)
                VALUES (9002,9001,'未来模块页面','PAGE','futurePage','/future/Page','/future/Page','future-module')
                """);
        jdbc.update("INSERT INTO sys_role_menu(role_id,menu_id) VALUES (1,9002)");
        assertThat(access.isSuperAdmin(userId)).isTrue();
        assertThat(access.snapshot(userId).getModules()).doesNotContain("future-module");
        assertThat(access.hasModuleAccess(userId, "future-module")).isFalse();
        assertThat(access.hasModuleAccess(userId, "menu")).isTrue();
        mvc.perform(get("/auth/me").session(auth.session()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.isSuperAdmin").value(true))
                .andExpect(jsonPath("$.data.modules.length()").value(19))
                .andExpect(jsonPath("$.data.routes.length()").value(6));
        // Configuration remains manageable even when this service version cannot serve its module.
        mvc.perform(get("/menus").session(auth.session()))
                .andExpect(status().isOk())
                .andExpect(
                        jsonPath("$.data[?(@.id == '9001')].children[0].page.moduleKey")
                                .value(contains("future-module")));
    }

    @Test
    void navigationPartitionsUseMetadataAndKeepFutureBusinessBeforeRenamedSystemRoots()
            throws Exception {
        Csrf auth = admin();
        // Existing installations can have a generated monitor root ID instead of seed 1008.
        jdbc.update(
                "INSERT INTO sys_menu(id,name,type,sort_order,navigation_group) "
                        + "VALUES (8800,'运行设施','DIRECTORY',0,'MONITOR')");
        jdbc.update("UPDATE sys_menu SET parent_id=8800 WHERE parent_id=1008");
        jdbc.update("DELETE FROM sys_menu WHERE id=1008");
        write(
                put("/menus/1001"),
                auth,
                """
                {"name":"基础设置","type":"DIRECTORY","sortOrder":0,"visible":true,"enabled":true,"version":"0"}
                """,
                200);
        String later = businessDirectory(auth, "后续业务", "LaterBusiness", 10000);
        // A business title equal to the old system label must not move it into a system partition.
        String earlier = businessDirectory(auth, "系统管理", "EarlierBusiness", 7);
        assertThat(
                        jdbc.queryForObject(
                                "SELECT navigation_group FROM sys_menu WHERE id=1001",
                                String.class))
                .isEqualTo("SYSTEM");
        assertThat(
                        jdbc.queryForObject(
                                "SELECT navigation_group FROM sys_menu WHERE id=?",
                                String.class,
                                Long.parseLong(later)))
                .isEqualTo("BUSINESS");
        List<String> expectedRoots =
                List.of("1100", earlier, "1200", "1600", "1300", later, "8800", "1001");
        var me =
                mvc.perform(get("/auth/me").session(auth.session()))
                        .andExpect(status().isOk())
                        .andReturn();
        var routes =
                json.readTree(me.getResponse().getContentAsString()).path("data").path("routes");
        var tree =
                mvc.perform(get("/menus").session(auth.session()))
                        .andExpect(status().isOk())
                        .andReturn();
        var roots = json.readTree(tree.getResponse().getContentAsString()).path("data");
        assertThat(routes.size()).isEqualTo(expectedRoots.size());
        assertThat(roots.size()).isEqualTo(expectedRoots.size());
        for (int index = 0; index < expectedRoots.size(); index++) {
            assertThat(routes.path(index).path("id").asText()).isEqualTo(expectedRoots.get(index));
            assertThat(roots.path(index).path("id").asText()).isEqualTo(expectedRoots.get(index));
        }
    }

    @Test
    void statusPageKeepsCameraModuleGrantAndDisabledAncestorRevokesIt() throws Exception {
        Csrf auth = admin();
        jdbc.update("DELETE FROM sys_role_menu WHERE menu_id IN (1101,1103,1105)");
        mvc.perform(get("/camera-status/devices").param("layer", "MEDIA").session(auth.session()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.total").value(0));
        mvc.perform(get("/camera-sources/options").session(auth.session()))
                .andExpect(status().isOk());
        jdbc.update("UPDATE sys_menu SET enabled=FALSE WHERE id=1100");
        mvc.perform(get("/camera-status/devices").param("layer", "MEDIA").session(auth.session()))
                .andExpect(status().isForbidden());
        mvc.perform(get("/camera-sources/options").session(auth.session()))
                .andExpect(status().isForbidden());
    }

    @Test
    void sourceManagementKeepsCameraPageAuthorizationWithoutASeparateSourcePage() throws Exception {
        Csrf auth = admin();
        assertThat(
                        jdbc.queryForObject(
                                "SELECT COUNT(*) FROM sys_menu WHERE route_name='CameraSources'",
                                Integer.class))
                .isZero();
        // Leave only the camera PAGE granting camera, while SUPER_ADMIN still needs that PAGE.
        jdbc.update("DELETE FROM sys_role_menu WHERE menu_id IN (1103,1105,1106)");
        mvc.perform(get("/camera-sources/options").session(auth.session()))
                .andExpect(status().isOk());
        jdbc.update("DELETE FROM sys_role_menu WHERE menu_id=1101");
        mvc.perform(get("/camera-sources/options").session(auth.session()))
                .andExpect(status().isForbidden());
    }

    private String businessDirectory(Csrf auth, String name, String key, int sort)
            throws Exception {
        String root =
                create(
                                auth,
                                """
                                {"name":"%s","type":"DIRECTORY","sortOrder":%d,"visible":true,"enabled":true}
                                """
                                        .formatted(name, sort))
                        .path("id")
                        .asText();
        create(
                auth,
                """
                {"parentId":"%s","name":"业务页","type":"PAGE","routeName":"%s","path":"/business/%s","componentKey":"/system/User","moduleKey":"user","sortOrder":0,"visible":true,"enabled":true}
                """
                        .formatted(root, key, key));
        return root;
    }

    @Test
    void nestedDirectoriesPublishCompleteAncestorsAndDisabledParentRevokesAccess()
            throws Exception {
        Csrf admin = admin();
        String rootId =
                create(
                                admin,
                                """
                {"name":"业务管理","type":"DIRECTORY","sortOrder":10,"visible":true,"enabled":true}
                """)
                        .path("id")
                        .asText();
        String branchId =
                create(
                                admin,
                                """
                {"parentId":"%s","name":"组织业务","type":"DIRECTORY","sortOrder":0,"visible":true,"enabled":true}
                """
                                        .formatted(rootId))
                        .path("id")
                        .asText();
        String groupId =
                create(
                                admin,
                                """
                {"parentId":"%s","name":"成员管理","type":"DIRECTORY","sortOrder":0,"visible":true,"enabled":true}
                """
                                        .formatted(branchId))
                        .path("id")
                        .asText();
        String pageId =
                create(
                                admin,
                                """
                {"parentId":"%s","name":"成员","type":"PAGE","routeName":"nestedUser","path":"/nested/User","moduleKey":"user","sortOrder":0,"visible":true,"enabled":true}
                """
                                        .formatted(groupId))
                        .path("id")
                        .asText();
        String roleId =
                write(post("/roles"), admin, "{\"code\":\"NESTED_VIEW\",\"name\":\"多层菜单成员\"}", 201)
                        .path("id")
                        .asText();
        write(
                put("/roles/" + roleId + "/menus"),
                admin,
                "{\"version\":\"0\",\"menuIds\":[\"" + pageId + "\"]}",
                200);
        String userId =
                write(post("/user"), admin, "{\"username\":\"NestedViewer\"}", 201)
                        .path("id")
                        .asText();
        jdbc.update(
                "UPDATE sys_user SET status=1,must_change_password=FALSE WHERE id=?",
                Long.parseLong(userId));
        write(
                put("/user/" + userId + "/roles"),
                admin,
                "{\"version\":\"0\",\"roleIds\":[\"" + roleId + "\"]}",
                200);
        Csrf viewer = login("NestedViewer", "Initial1!");
        mvc.perform(get("/auth/me").session(viewer.session()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.routes[0].name").value("业务管理"))
                .andExpect(
                        jsonPath("$.data.routes[0].children[0].children[0].children[0].path")
                                .value("/nested/User"));
        mvc.perform(get("/user/page").session(viewer.session())).andExpect(status().isOk());
        jdbc.update("UPDATE sys_menu SET enabled=FALSE WHERE id=?", Long.parseLong(branchId));
        mvc.perform(get("/auth/me").session(viewer.session()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.routes.length()").value(0));
        mvc.perform(get("/user/page").session(viewer.session())).andExpect(status().isForbidden());
    }

    @RestController
    @Profile("dynamic-module-test")
    @ModuleAccess("example")
    static class ExampleEndpoints {
        @GetMapping("/example/probe")
        R<String> read() {
            return R.success("example");
        }

        @PostMapping("/example/probe")
        R<String> write() {
            return R.success("example");
        }
    }

    @RestController
    @Profile("dynamic-module-test")
    static class UndeclaredEndpoints {
        @GetMapping("/dynamic/undeclared")
        R<String> read() {
            return R.success("must not be called");
        }
    }

    @Test
    void rejectsCyclesAndExcessDepthAndSuppressesRoutesBelowDisabledAncestors() throws Exception {
        Csrf auth = admin();
        String rootId =
                create(
                                auth,
                                """
                                {"name":"根目录","type":"DIRECTORY","sortOrder":0,"visible":true,"enabled":true}
                                """)
                        .path("id")
                        .asText();
        String childId =
                create(
                                auth,
                                """
                                {"parentId":"%s","name":"子目录","type":"DIRECTORY","sortOrder":0,"visible":true,"enabled":true}
                                """
                                        .formatted(rootId))
                        .path("id")
                        .asText();
        create(
                auth,
                """
                {"parentId":"%s","name":"用户页","type":"PAGE","routeName":"UserPage","path":"/test/users","componentKey":"/system/User","moduleKey":"user","sortOrder":0,"visible":true,"enabled":true}
                """
                        .formatted(childId));
        mvc.perform(
                        put("/menus/" + rootId)
                                .session(auth.session())
                                .header(auth.header(), auth.token())
                                .contentType("application/json")
                                .content(
                                        """
                                        {"parentId":"%s","name":"根目录","type":"DIRECTORY","sortOrder":0,"visible":true,"enabled":true,"version":"0"}
                                        """
                                                .formatted(childId)))
                .andExpect(status().isConflict());
        mvc.perform(
                        put("/menus/" + rootId)
                                .session(auth.session())
                                .header(auth.header(), auth.token())
                                .contentType("application/json")
                                .content(
                                        """
                                        {"name":"根目录","type":"DIRECTORY","sortOrder":0,"visible":true,"enabled":false,"version":"0"}
                                        """))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.children.length()").value(0));
        mvc.perform(get("/auth/me").session(auth.session()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.routes.length()").value(6));
        mvc.perform(get("/menus").session(auth.session()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data[1].enabled").value(false));

        String parent = childId;
        for (int level = 3; level <= 5; level++) {
            parent =
                    create(
                                    auth,
                                    """
                                    {"parentId":"%s","name":"第%d层","type":"DIRECTORY","sortOrder":0,"visible":true,"enabled":true}
                                    """
                                            .formatted(parent, level))
                            .path("id")
                            .asText();
        }
        mvc.perform(
                        post("/menus")
                                .session(auth.session())
                                .header(auth.header(), auth.token())
                                .contentType("application/json")
                                .content(
                                        """
                                        {"parentId":"%s","name":"超深页面","type":"PAGE","routeName":"TooDeep","path":"/too-deep","componentKey":"/system/User","moduleKey":"user","sortOrder":0,"visible":true,"enabled":true}
                                        """
                                                .formatted(parent)))
                .andExpect(status().isConflict());
    }

    @Test
    void ordinaryMenuEditorCreatesPageForSuperAdministratorOnly() throws Exception {
        Csrf admin = admin();
        String roleId =
                write(post("/roles"), admin, "{\"code\":\"MENU_EDITOR\",\"name\":\"菜单维护员\"}", 201)
                        .path("id")
                        .asText();
        write(
                put("/roles/" + roleId + "/menus"),
                admin,
                "{\"version\":\"0\",\"menuIds\":[\"1004\"]}",
                200);
        String userId =
                write(post("/user"), admin, "{\"username\":\"MenuEditor01\"}", 201)
                        .path("id")
                        .asText();
        jdbc.update(
                "UPDATE sys_user SET status=1,must_change_password=FALSE WHERE id=?",
                Long.parseLong(userId));
        write(
                put("/user/" + userId + "/roles"),
                admin,
                "{\"version\":\"0\",\"roleIds\":[\"" + roleId + "\"]}",
                200);
        Csrf editor = login("MenuEditor01", "Initial1!");
        mvc.perform(get("/user/page").session(editor.session())).andExpect(status().isForbidden());
        String menuId =
                create(
                                editor,
                                """
                {"name":"新增用户页","type":"PAGE","routeName":"NewUserPage","path":"/new/users","componentKey":"/system/User","moduleKey":"user","sortOrder":0,"visible":false,"enabled":true}
                """)
                        .path("id")
                        .asText();
        assertThat(
                        jdbc.queryForList(
                                "SELECT role_id FROM sys_role_menu WHERE menu_id=?",
                                Long.class,
                                Long.parseLong(menuId)))
                .containsExactly(1L);
        mvc.perform(get("/user/page").session(editor.session())).andExpect(status().isForbidden());
        mvc.perform(get("/auth/me").session(editor.session()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.routes.length()").value(1))
                .andExpect(jsonPath("$.data.routes[0].children[0].path").value("/system/menus"));
        mvc.perform(
                        delete("/menus/" + menuId)
                                .session(editor.session())
                                .header(editor.header(), editor.token())
                                .header("If-Match", "\"0\""))
                .andExpect(status().isOk());
        assertThat(
                        jdbc.queryForObject(
                                "SELECT COUNT(*) FROM sys_role_menu WHERE menu_id=?",
                                Integer.class,
                                Long.parseLong(menuId)))
                .isZero();
        String changes =
                jdbc.queryForObject(
                        "SELECT changes FROM sys_operation_log WHERE action='MENU_DELETE' AND target_id=?",
                        String.class,
                        Long.parseLong(menuId));
        assertThat(json.readTree(changes).path("name").asText()).isEqualTo("新增用户页");
    }

    @Test
    void lazyTreeReturnsOnlyTheRequestedLayerAndKeepsFilteringAndFullTreeCompatible()
            throws Exception {
        Csrf actor = admin();
        JsonNode root =
                create(
                        actor,
                        "{\"name\":\"分层目录\",\"type\":\"DIRECTORY\",\"sortOrder\":0,\"visible\":true,\"enabled\":true}");
        String rootId = root.path("id").asText();
        JsonNode nested =
                create(
                        actor,
                        "{\"parentId\":\"%s\",\"name\":\"下级目录\",\"type\":\"DIRECTORY\",\"sortOrder\":0,\"visible\":true,\"enabled\":true}"
                                .formatted(rootId));
        String nestedId = nested.path("id").asText();
        JsonNode page =
                create(
                        actor,
                        "{\"parentId\":\"%s\",\"name\":\"分层目标页\",\"type\":\"PAGE\",\"routeName\":\"LazyUsers\",\"path\":\"/lazy/users\",\"componentKey\":\"/system/User\",\"moduleKey\":\"user\",\"sortOrder\":0,\"visible\":true,\"enabled\":true}"
                                .formatted(nestedId));
        mvc.perform(
                        get("/menus")
                                .session(actor.session())
                                .param("lazy", "true")
                                .param("name", "分层目标页"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.length()").value(1))
                .andExpect(jsonPath("$.data[0].id").value(rootId))
                .andExpect(jsonPath("$.data[0].children.length()").value(0))
                .andExpect(jsonPath("$.data[0].hasChildren").value(true));
        mvc.perform(
                        get("/menus")
                                .session(actor.session())
                                .param("lazy", "true")
                                .param("parentId", rootId)
                                .param("name", "分层目标页"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.length()").value(1))
                .andExpect(jsonPath("$.data[0].id").value(nestedId))
                .andExpect(jsonPath("$.data[0].children.length()").value(0))
                .andExpect(jsonPath("$.data[0].hasChildren").value(true));
        mvc.perform(
                        get("/menus")
                                .session(actor.session())
                                .param("lazy", "true")
                                .param("parentId", nestedId))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.length()").value(1))
                .andExpect(jsonPath("$.data[0].id").value(page.path("id").asText()))
                .andExpect(jsonPath("$.data[0].hasChildren").value(false));
        mvc.perform(get("/menus").session(actor.session()).param("name", "分层目标页"))
                .andExpect(status().isOk())
                .andExpect(
                        jsonPath("$.data[0].children[0].children[0].id")
                                .value(page.path("id").asText()));
        // A filter must not make a parent with hidden children look safe to delete.
        mvc.perform(
                        get("/menus")
                                .session(actor.session())
                                .param("lazy", "true")
                                .param("name", "分层目录"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data[0].hasChildren").value(true));
        mvc.perform(
                        get("/menus")
                                .session(actor.session())
                                .param("lazy", "true")
                                .param("parentId", rootId)
                                .param("name", "分层目录"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.length()").value(0));
    }

    @Test
    void lazyTreeValidatesParentAndDoesNotChangePublishedNavigation() throws Exception {
        Csrf actor = admin();
        for (String invalid : List.of("0", "-1", "abc", "9223372036854775808")) {
            mvc.perform(
                            get("/menus")
                                    .session(actor.session())
                                    .param("lazy", "true")
                                    .param("parentId", invalid))
                    .andExpect(status().isBadRequest());
        }
        mvc.perform(get("/menus").session(actor.session()).param("parentId", "1001"))
                .andExpect(status().isBadRequest());
        mvc.perform(
                        get("/menus")
                                .session(actor.session())
                                .param("lazy", "true")
                                .param("parentId", "1002"))
                .andExpect(status().isBadRequest());
        mvc.perform(
                        get("/menus")
                                .session(actor.session())
                                .param("lazy", "true")
                                .param("parentId", "999999"))
                .andExpect(status().isNotFound());
        mvc.perform(get("/auth/me").session(actor.session()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.routes[?(@.id == '1001')].children[0].path").exists())
                .andExpect(jsonPath("$.data.routes[?(@.id == '1001')].hasChildren").doesNotExist());
    }

    private JsonNode write(
            org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder request,
            Csrf auth,
            String body,
            int expectedStatus)
            throws Exception {
        MvcResult result =
                mvc.perform(
                                request.session(auth.session())
                                        .header(auth.header(), auth.token())
                                        .contentType("application/json")
                                        .content(body))
                        .andExpect(status().is(expectedStatus))
                        .andReturn();
        return json.readTree(result.getResponse().getContentAsString()).path("data");
    }

    private JsonNode create(Csrf auth, String body) throws Exception {
        MvcResult result =
                mvc.perform(
                                post("/menus")
                                        .session(auth.session())
                                        .header(auth.header(), auth.token())
                                        .contentType("application/json")
                                        .content(body))
                        .andExpect(status().isCreated())
                        .andExpect(jsonPath("$.code").value("SUCCESS"))
                        .andReturn();
        JsonNode data = json.readTree(result.getResponse().getContentAsString()).path("data");
        assertThat(result.getResponse().getHeader("Location"))
                .isEqualTo("/menus/" + data.path("id").asText());
        return data;
    }

    private Csrf admin() throws Exception {
        bootstrap.initialize("Admin01", null, "AdminPass1!", null);
        return login("Admin01", "AdminPass1!");
    }

    private Csrf login(String username, String password) throws Exception {
        Csrf csrf = csrf(null);
        MockHttpSession session =
                (MockHttpSession)
                        mvc.perform(
                                        loginRequest(mvc, json, csrf.session(), username, password)
                                                .header(csrf.header(), csrf.token()))
                                .andExpect(status().isOk())
                                .andReturn()
                                .getRequest()
                                .getSession(false);
        return csrf(session);
    }

    private Csrf csrf(MockHttpSession session) throws Exception {
        var request = get("/auth/csrf");
        if (session != null) request.session(session);
        MvcResult result = mvc.perform(request).andExpect(status().isOk()).andReturn();
        JsonNode data = json.readTree(result.getResponse().getContentAsString()).path("data");
        return new Csrf(
                (MockHttpSession) result.getRequest().getSession(false),
                data.path("headerName").asText(),
                data.path("token").asText());
    }

    private record Csrf(MockHttpSession session, String header, String token) {}
}
