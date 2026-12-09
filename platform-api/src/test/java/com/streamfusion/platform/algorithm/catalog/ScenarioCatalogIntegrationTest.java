package com.streamfusion.platform.algorithm.catalog;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import com.fasterxml.jackson.databind.JsonNode;
import com.streamfusion.platform.algorithm.catalog.controller.ScenarioCatalogController;
import com.streamfusion.platform.support.CameraTestSupport;
import java.util.Map;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerMapping;

@SpringBootTest(
        properties = {
            "spring.datasource.url=jdbc:h2:mem:algorithm_catalog;MODE=MySQL;DB_CLOSE_DELAY=-1",
            "platform.auth.initial-password=Initial1!",
            "platform.algorithm.scenario-contracts[helmet_missing]=standard-1",
            "platform.algorithm.scenario-contracts[phone_playing]=standard-1",
            "platform.algorithm.scenario-contracts[gate_state]=none-1"
        })
@AutoConfigureMockMvc
@ActiveProfiles("it")
class ScenarioCatalogIntegrationTest extends CameraTestSupport {
    private static final String S = "/algorithm/scenarios";

    @Test
    void taskOptionsPreferEnabledFireRegardlessOfDisplayName() throws Exception {
        var auth = admin();
        var options = "/algorithm/tasks/scenario-options?size=1";
        var fireContract = read(S + "/parameter-contracts", auth).path("fire_detect");
        assertThat(fireContract.path("parameterRevision").asText()).isEqualTo("standard-1");
        assertThat(fireContract.at("/defaults/hitRule").asText()).isEqualTo("CENTER");
        write(
                post(S),
                auth,
                Map.of("name", "A", "category", "PPE", "scenarioCode", "helmet_missing"),
                201);
        var fire = read(options, auth).get(0);
        assertThat(fire.path("scenarioCode").asText()).isEqualTo("fire_detect");
        assertThat(fire.path("name").asText()).isEqualTo("火焰检测");
        var firePath = S + "/" + fire.path("id").asText();
        var renamed =
                write(
                        put(firePath),
                        auth,
                        Map.of("version", "0", "name", "Z", "category", "ENVIRONMENT"),
                        200);
        assertThat(read(options, auth).at("/0/id")).isEqualTo(fire.path("id"));
        write(
                post(firePath + "/disable"),
                auth,
                Map.of("version", renamed.path("version").asText()),
                200);
        assertThat(read(options, auth).at("/0/scenarioCode").asText()).isEqualTo("helmet_missing");
    }

    @Test
    void unsetFieldsAlwaysResolveToFullEffectiveDefaults() throws Exception {
        var auth = admin();
        var values = Map.of("hitRule", "CENTER");
        var scene =
                write(
                        post(S),
                        auth,
                        Map.of(
                                "name",
                                "门状态",
                                "scenarioCode",
                                "gate_state",
                                "category",
                                "PPE",
                                "defaults",
                                values),
                        201);
        assertThat(scene.at("/contract/parameterRevision").asText()).isEqualTo("standard-1");
        assertThat(scene.at("/contract/defaults/hitRule").asText()).isEqualTo("CENTER");
        assertThat(scene.at("/contract/defaults/confidence").asDouble()).isEqualTo(0.60);
        assertThat(scene.at("/contract/defaults/holdSeconds").asInt()).isEqualTo(2);
        assertThat(scene.at("/contract/defaults/cooldownSeconds").asInt()).isEqualTo(60);
        String path = S + "/" + scene.path("id").asText();
        var changed =
                write(
                        put(path),
                        auth,
                        Map.of(
                                "version",
                                "0",
                                "name",
                                "门状态",
                                "category",
                                "PPE",
                                "defaults",
                                Map.of("confidence", 0.81)),
                        200);
        assertThat(changed.at("/contract/parameterRevision").asText()).isEqualTo("standard-1");
        assertThat(changed.at("/contract/defaults/confidence").asDouble()).isEqualTo(0.81);
        assertThat(changed.at("/contract/defaults/holdSeconds").asInt()).isEqualTo(2);
        assertThat(changed.at("/contract/defaults/cooldownSeconds").asInt()).isEqualTo(60);
        assertThat(changed.at("/contract/defaults/hitRule").asText()).isEqualTo("BOTTOM_CENTER");
        var cleared =
                write(
                        put(path),
                        auth,
                        Map.of(
                                "version",
                                "1",
                                "name",
                                "门状态",
                                "category",
                                "PPE",
                                "defaults",
                                Map.of()),
                        200);
        assertThat(cleared.at("/contract/parameterRevision").asText()).isEqualTo("standard-1");
        assertThat(read(path, auth).at("/contract/defaults/confidence").asDouble()).isEqualTo(0.60);
    }

    @Test
    void contractControlsDefaultEditsAndLegacyUpdatesPreserveThem() throws Exception {
        var auth = admin();
        assertThat(
                        read(S + "/parameter-contracts", auth)
                                .at("/phone_playing/defaults/holdSeconds")
                                .asInt())
                .isEqualTo(180);
        var defaults =
                Map.of(
                        "confidence",
                        0.8,
                        "holdSeconds",
                        3,
                        "cooldownSeconds",
                        90,
                        "hitRule",
                        "OVERLAP",
                        "overlapFraction",
                        0.25);
        var scene =
                write(
                        post(S),
                        auth,
                        Map.of(
                                "name",
                                "安全帽",
                                "category",
                                "PPE",
                                "scenarioCode",
                                "helmet_missing",
                                "defaults",
                                defaults),
                        201);
        var path = S + "/" + scene.path("id").asText();
        assertThat(scene.at("/contract/defaults/confidence").asDouble()).isEqualTo(0.8);
        var renamed =
                write(
                        put(path),
                        auth,
                        Map.of("version", "0", "name", "已改名", "category", "PPE"),
                        200);
        assertThat(renamed.path("contract")).isEqualTo(scene.path("contract"));
        var invalid = new java.util.HashMap<String, Object>(defaults);
        invalid.put("confidence", 1.2);
        write(
                put(path),
                auth,
                Map.of("version", "1", "name", "已改名", "category", "PPE", "defaults", invalid),
                400);
        invalid.put("confidence", 0.8);
        invalid.remove("overlapFraction");
        write(
                put(path),
                auth,
                Map.of("version", "1", "name", "已改名", "category", "PPE", "defaults", invalid),
                400);
        write(
                post(S),
                auth,
                Map.of(
                        "name",
                        "积水识别",
                        "category",
                        "PPE",
                        "scenarioCode",
                        "custom_scene",
                        "defaults",
                        defaults),
                201);
        assertThat(read(path, auth)).isEqualTo(renamed);
    }

    @Test
    void authorizedCrudChecksVersionAndDoesNotLetOldPagesWriteARecreatedCode() throws Exception {
        var user = admin();
        JsonNode first = create(user, "helmet_missing");
        String path = S + "/" + first.path("id").asText();
        assertThat(first.path("scenarioCode").asText()).isEqualTo("helmet_missing");
        assertThat(first.path("enabled").asBoolean()).isTrue();
        assertThat(first.has("description")).isFalse();
        assertThat(first.has("defaultReleaseVersion")).isFalse();
        assertThat(first.has("hasPublished")).isFalse();
        write(
                post(S),
                user,
                Map.of("name", "重复", "category", "PPE", "scenarioCode", "helmet_missing"),
                409);
        assertThat(
                        read(S + "?keyword=helmet_&category=PPE&enabled=true", user)
                                .path("total")
                                .asInt())
                .isEqualTo(1);
        assertThat(read(S + "?keyword=not_found", user).path("total").asInt()).isZero();
        write(
                put(path),
                user,
                Map.of("name", "改名", "category", "PPE", "scenarioCode", "changed", "version", "0"),
                400);
        var edited =
                write(
                        put(path),
                        user,
                        Map.of("name", "1号线", "category", "OTHER", "version", "0"),
                        200);
        assertThat(edited.path("scenarioCode").asText())
                .isEqualTo(first.path("scenarioCode").asText());
        write(post(path + "/disable"), user, Map.of("version", "0"), 409);
        var disabled = write(post(path + "/disable"), user, Map.of("version", "1"), 200);
        assertThat(disabled.path("enabled").asBoolean()).isFalse();
        invoke(delete(path), user, null, 428);
        invoke(delete(path).header("If-Match", "invalid"), user, null, 400);
        invoke(delete(path).header("If-Match", "\"1\""), user, null, 412);
        invoke(delete(path).header("If-Match", "\"2\""), user, null, 200);
        JsonNode replacement = create(user, "helmet_missing");
        assertThat(replacement.path("id")).isNotEqualTo(first.path("id"));
        write(post(path + "/disable"), user, Map.of("version", "0"), 404);
        mvc.perform(get(S)).andExpect(status().isUnauthorized());
        mvc.perform(post(S).session(user.session()).contentType("application/json").content("{}"))
                .andExpect(status().isForbidden());
        jdbc.update("UPDATE sys_menu SET enabled=FALSE WHERE module_key='algorithm_catalog'");
        mvc.perform(get(S).session(user.session())).andExpect(status().isForbidden());
        write(
                post(S),
                user,
                Map.of("name", "未授权", "category", "PPE", "scenarioCode", "unauthorized"),
                403);
    }

    @Test
    void detectsHistoricalReferencesWithoutDependingOnAnArchiveAtRuntime() throws Exception {
        var user = admin();
        var scene = create(user, "helmet_missing");
        String id = scene.path("id").asText();
        jdbc.execute(
                "CREATE TABLE legacy_scenario_reference (scene_id BIGINT REFERENCES algo_scenario(id))");
        try {
            jdbc.update(
                    "INSERT INTO legacy_scenario_reference(scene_id) VALUES (?)",
                    Long.parseLong(id));
            var conflict =
                    invoke(delete(S + "/" + id).header("If-Match", "\"0\""), user, null, 409);
            assertThat(
                            json.readTree(conflict.getResponse().getContentAsByteArray())
                                    .path("code")
                                    .asText())
                    .isEqualTo("SCENARIO_IN_USE");
            assertThat(read(S + "/" + id, user)).isEqualTo(scene);
            var disabled =
                    write(post(S + "/" + id + "/disable"), user, Map.of("version", "0"), 200);
            assertThat(disabled.path("enabled").asBoolean()).isFalse();
        } finally {
            jdbc.execute("DROP TABLE legacy_scenario_reference");
        }
    }

    @Test
    void algorithmCatalogOnlyExposesSceneAndCategoryOperations() {
        var mappings =
                mvc.getDispatcherServlet()
                        .getWebApplicationContext()
                        .getBean(
                                "requestMappingHandlerMapping", RequestMappingHandlerMapping.class);
        var catalogPaths =
                mappings.getHandlerMethods().entrySet().stream()
                        .filter(
                                entry ->
                                        entry.getValue()
                                                .getBeanType()
                                                .getPackageName()
                                                .equals(
                                                        ScenarioCatalogController.class
                                                                .getPackageName()))
                        .flatMap(entry -> entry.getKey().getPatternValues().stream())
                        .collect(Collectors.toSet());
        assertThat(catalogPaths)
                .containsExactlyInAnyOrder(
                        S,
                        S + "/{id}",
                        S + "/{id}/enable",
                        S + "/{id}/disable",
                        S + "/category-options",
                        S + "/parameter-contracts",
                        S + "/{id}/usage",
                        "/algorithm/scenario-categories",
                        "/algorithm/scenario-categories/{id}");
    }

    @Test
    void auditFailureRollsBackTheBusinessEdit() throws Exception {
        var user = admin();
        var scene = create(user, "helmet_missing");
        String path = S + "/" + scene.get("id").asText();
        jdbc.execute(
                "ALTER TABLE sys_operation_log ADD CONSTRAINT reject_scene_update_audit CHECK (action <> 'SCENARIO_UPDATE')");
        try {
            write(put(path), user, Map.of("version", "0", "name", "新名", "category", "OTHER"), 500);
            assertThat(read(path, user)).isEqualTo(scene);
        } finally {
            jdbc.execute("ALTER TABLE sys_operation_log DROP CONSTRAINT reject_scene_update_audit");
        }
    }

    private JsonNode create(Csrf user, String code) throws Exception {
        return write(
                post(S),
                user,
                Map.of("name", "未戴安全帽", "category", "PPE", "scenarioCode", code),
                201);
    }

    private MvcResult invoke(
            MockHttpServletRequestBuilder request, Csrf user, Object body, int expected)
            throws Exception {
        request.session(user.session()).header(user.header(), user.token());
        if (body != null)
            request.contentType("application/json").content(json.writeValueAsBytes(body));
        return mvc.perform(request).andExpect(status().is(expected)).andReturn();
    }
}
