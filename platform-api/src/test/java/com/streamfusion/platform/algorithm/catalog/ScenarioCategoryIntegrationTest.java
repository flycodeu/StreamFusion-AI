package com.streamfusion.platform.algorithm.catalog;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import com.streamfusion.platform.support.CameraTestSupport;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

class ScenarioCategoryIntegrationTest extends CameraTestSupport {
    private static final String CATEGORIES = "/algorithm/scenario-categories";
    private static final String SCENES = "/algorithm/scenarios";
    private static final String OPTIONS = SCENES + "/category-options";

    @Test
    void optionsKeepTheDictionaryOrderAndTotalAcrossPages() throws Exception {
        var user = admin();
        var second = read(OPTIONS + "?page=2&size=2", user);
        assertThat(second.path("total").asInt()).isEqualTo(5);
        assertThat(second.path("items").size()).isEqualTo(2);
        assertThat(second.at("/items/0/code").asText()).isEqualTo("ENVIRONMENT");
        assertThat(second.at("/items/1/code").asText()).isEqualTo("OBJECT_DETECTION");
        var last = read(OPTIONS + "?page=3&size=2", user);
        assertThat(last.path("items").size()).isEqualTo(1);
        assertThat(last.at("/items/0/code").asText()).isEqualTo("OTHER");
        assertThat(read(OPTIONS + "?page=4&size=2", user).path("items").size()).isZero();
    }

    @Test
    void renamingAndFilteringUseTheLiveDictionaryAndReferencedCategoriesStayProtected()
            throws Exception {
        var user = admin();
        var original = read(OPTIONS, user);
        assertThat(original.path("total").asInt()).isEqualTo(5);
        assertThat(original.at("/items/0/code").asText()).isEqualTo("PPE");
        var body = Map.of("code", "ROBOT_CELL", "name", "机器人作业");
        var category = write(post(CATEGORIES), user, body, 201);
        String path = CATEGORIES + "/" + category.get("id").asText();
        write(post(CATEGORIES), user, Map.of("code", "ROBOT_CELL", "name", "重复编码"), 409);
        write(post(CATEGORIES), user, Map.of("code", "ROBOT_TWO", "name", "机器人作业"), 409);
        write(post(CATEGORIES), user, Map.of("code", "invalid", "name", "非法"), 400);
        write(
                post(SCENES),
                user,
                Map.of("scenarioCode", "test", "name", "未知分类", "category", "MISSING"),
                400);
        var scene =
                write(
                        post(SCENES),
                        user,
                        Map.of(
                                "scenarioCode",
                                "robot_guard",
                                "name",
                                "机器人防护",
                                "category",
                                "ROBOT_CELL"),
                        201);
        assertThat(scene.get("categoryName").asText()).isEqualTo("机器人作业");
        var edited = write(put(path), user, Map.of("name", " 协作机器人 ", "version", "0"), 200);
        assertThat(edited.get("name").asText()).isEqualTo("协作机器人");
        assertThat(edited.get("usageCount").asInt()).isEqualTo(1);
        write(put(path), user, Map.of("name", "过期修改", "version", "0"), 409);
        assertThat(
                        read(OPTIONS + "?keyword=ROBOT_&page=1&size=1", user)
                                .at("/items/0/name")
                                .asText())
                .isEqualTo("协作机器人");
        var filtered = read(SCENES + "?category=ROBOT_CELL", user);
        assertThat(filtered.path("total").asInt()).isEqualTo(1);
        assertThat(filtered.at("/items/0/categoryName").asText()).isEqualTo("协作机器人");
        mvc.perform(
                        delete(path)
                                .session(user.session())
                                .header(user.header(), user.token())
                                .header("If-Match", "\"1\""))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("CATEGORY_IN_USE"));
        write(
                put(SCENES + "/" + scene.get("id").asText()),
                user,
                Map.of("name", "机器人防护", "category", "OTHER", "version", "0"),
                200);
        mvc.perform(
                        delete(path)
                                .session(user.session())
                                .header(user.header(), user.token())
                                .header("If-Match", "\"0\""))
                .andExpect(status().isPreconditionFailed());
        mvc.perform(
                        delete(path)
                                .session(user.session())
                                .header(user.header(), user.token())
                                .header("If-Match", "\"1\""))
                .andExpect(status().isOk());
        assertThat(read(OPTIONS + "?keyword=ROBOT_CELL", user).get("total").asInt()).isZero();
        assertThat(
                        jdbc.queryForObject(
                                "SELECT COUNT(*) FROM sys_operation_log WHERE target_type='ALGO_SCENARIO_CATEGORY' AND target_id=?",
                                Integer.class,
                                category.get("id").asText()))
                .isEqualTo(3);
    }

    @Test
    void sceneEditorsCanChooseCategoriesAndOnlyCategoryEditorsCanManageThem() throws Exception {
        admin();
        jdbc.update(
                "INSERT INTO sys_user(id,username,password,status,must_change_password) SELECT 5001,'CatalogEditor',password,1,FALSE FROM sys_user WHERE username='CameraAdmin'");
        jdbc.update(
                "INSERT INTO sys_role(id,code,name,status) VALUES(6001,'EDITOR','编辑人员','ENABLED')");
        jdbc.update("INSERT INTO sys_user_role(user_id,role_id) VALUES(5001,6001)");
        jdbc.update("INSERT INTO sys_role_menu(role_id,menu_id) VALUES(6001,1107)");
        var editor = login("CatalogEditor", "AdminPass1!");
        mvc.perform(get(OPTIONS).session(editor.session())).andExpect(status().isOk());
        mvc.perform(get(CATEGORIES).session(editor.session())).andExpect(status().isForbidden());
        write(post(CATEGORIES), editor, Map.of("code", "GUARD", "name", "现场防护"), 403);
        jdbc.update("DELETE FROM sys_role_menu WHERE role_id=6001");
        jdbc.update("INSERT INTO sys_role_menu(role_id,menu_id) VALUES(6001,1201)");
        mvc.perform(get(CATEGORIES).session(editor.session())).andExpect(status().isOk());
        write(post(CATEGORIES), editor, Map.of("code", "GUARD", "name", "现场防护"), 201);
        mvc.perform(get(OPTIONS).session(editor.session())).andExpect(status().isForbidden());
        mvc.perform(get(SCENES).session(editor.session())).andExpect(status().isForbidden());
    }

    @Test
    void assigningASceneAndDeletingItsCategoryCannotLeaveAnOrphan() throws Exception {
        var user = admin();
        var saved = write(post(CATEGORIES), user, Map.of("code", "SHARED", "name", "并发分类"), 201);
        var deleting =
                delete(CATEGORIES + "/" + saved.get("id").asText()).header("If-Match", "\"0\"");
        var creation =
                post(SCENES)
                        .contentType("application/json")
                        .content(
                                json.writeValueAsBytes(
                                        Map.of(
                                                "scenarioCode",
                                                "concurrent",
                                                "name",
                                                "并发场景",
                                                "category",
                                                "SHARED")));
        CountDownLatch start = new CountDownLatch(1);
        try (var threads = Executors.newFixedThreadPool(2)) {
            var create = threads.submit(sendAfter(start, creation, user));
            var remove = threads.submit(sendAfter(start, deleting, user));
            start.countDown();
            int createStatus = create.get(15, TimeUnit.SECONDS);
            int deleteStatus = remove.get(15, TimeUnit.SECONDS);
            if (createStatus == 201) {
                assertThat(deleteStatus).isEqualTo(409);
                assertThat(
                                read(CATEGORIES + "/" + saved.get("id").asText(), user)
                                        .get("usageCount")
                                        .asInt())
                        .isOne();
            } else {
                assertThat(createStatus).isEqualTo(400);
                assertThat(deleteStatus).isEqualTo(200);
                assertThat(read(SCENES + "?category=SHARED", user).get("total").asInt()).isZero();
            }
        }
    }

    private Callable<Integer> sendAfter(
            CountDownLatch start, MockHttpServletRequestBuilder request, Csrf user) {
        return () -> {
            assertThat(start.await(10, TimeUnit.SECONDS)).isTrue();
            return mvc.perform(request.session(user.session()).header(user.header(), user.token()))
                    .andReturn()
                    .getResponse()
                    .getStatus();
        };
    }
}
