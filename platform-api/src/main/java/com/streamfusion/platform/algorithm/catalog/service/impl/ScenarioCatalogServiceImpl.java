package com.streamfusion.platform.algorithm.catalog.service.impl;

import com.streamfusion.platform.algorithm.catalog.mapper.ScenarioMapper;
import com.streamfusion.platform.algorithm.catalog.pojo.dto.CatalogPageQueryDto;
import com.streamfusion.platform.algorithm.catalog.pojo.dto.ScenarioCreateDto;
import com.streamfusion.platform.algorithm.catalog.pojo.dto.ScenarioQueryDto;
import com.streamfusion.platform.algorithm.catalog.pojo.dto.ScenarioUpdateDto;
import com.streamfusion.platform.algorithm.catalog.pojo.entity.ScenarioEntity;
import com.streamfusion.platform.algorithm.catalog.pojo.vo.CategoryOptionVo;
import com.streamfusion.platform.algorithm.catalog.pojo.vo.ScenarioUsageVo;
import com.streamfusion.platform.algorithm.catalog.pojo.vo.ScenarioVo;
import com.streamfusion.platform.algorithm.catalog.service.ScenarioCatalogService;
import com.streamfusion.platform.algorithm.catalog.service.ScenarioParameterService;
import com.streamfusion.platform.audit.pojo.dto.AuditContextDto;
import com.streamfusion.platform.camera.scope.CameraAccessService;
import com.streamfusion.platform.common.exception.BusinessException;
import com.streamfusion.platform.common.exception.ErrorCode;
import com.streamfusion.platform.common.pojo.vo.PageResultVo;
import com.streamfusion.platform.system.auth.service.CurrentUserService;
import java.sql.SQLException;
import java.util.List;
import java.util.Map;
import lombok.RequiredArgsConstructor;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
@Transactional(isolation = Isolation.READ_COMMITTED)
public class ScenarioCatalogServiceImpl implements ScenarioCatalogService {
    private final ScenarioParameterService parameters;
    private final CatalogWriteContext writes;
    private final CatalogQueryService query;
    private final ScenarioMapper mapper;
    private final CameraAccessService cameraAccess;
    private final CurrentUserService users;

    @Override
    @Transactional(readOnly = true)
    public ScenarioUsageVo usage(String key, CatalogPageQueryDto input) {
        long id = CatalogRules.id(key);
        query.scene(id);
        var page = input.<ScenarioUsageVo.Task>toPage();
        var actor = cameraAccess.readActor();
        if (users.hasModuleAccess(actor.userId(), "camera")
                && users.hasModuleAccess(actor.userId(), "algorithm_task"))
            mapper.usageTasks(page, id, cameraAccess.visibility(actor));
        return new ScenarioUsageVo(
                mapper.occupied(id),
                mapper.historical(id),
                PageResultVo.from(page, page.getRecords()));
    }

    @Transactional(readOnly = true)
    @Override
    public PageResultVo<ScenarioVo> list(ScenarioQueryDto filter) {
        return query.list(filter);
    }

    @Transactional(readOnly = true)
    @Override
    public PageResultVo<CategoryOptionVo> categoryOptions(CatalogPageQueryDto filter) {
        return query.categoryOptions(filter);
    }

    @Transactional(readOnly = true)
    @Override
    public ScenarioVo get(String id) {
        return query.scene(CatalogRules.id(id));
    }

    @Override
    public ScenarioVo create(ScenarioCreateDto input, AuditContextDto context) {
        String code = CatalogRules.code(input.scenarioCode());
        String name = CatalogRules.name(input.name());
        long actor = writes.actorForWrite();
        String category = query.requireCategoryCode(input.category());
        long id = writes.newId();
        var now = writes.now();
        try {
            var row = new ScenarioEntity();
            row.setId(id);
            row.setName(name);
            row.setVersion(0L);
            row.setScenarioCode(code);
            if (input.defaults() != null)
                row.setDefaultsJson(parameters.encode(input.defaults(), List.of(), false));
            row.setCategory(category);
            row.setEnabled(true);
            row.setCreatedBy(actor);
            row.setUpdatedBy(actor);
            row.setCreatedAt(now);
            row.setUpdatedAt(now);
            mapper.insert(row);
        } catch (DuplicateKeyException ex) {
            throw BusinessException.error(ErrorCode.CONFLICT);
        }
        writes.audit(
                actor,
                "ALGO_SCENARIO",
                id,
                "SCENARIO_CREATE",
                context,
                Map.of("code", code, "name", name, "category", category));
        return query.scene(id);
    }

    @Override
    public ScenarioVo update(String idValue, ScenarioUpdateDto input, AuditContextDto context) {
        String name = CatalogRules.name(input.name());
        long id = CatalogRules.id(idValue);
        long actor = writes.actorForWrite();
        var scene = query.lockScene(id);
        CatalogRules.expectVersion(input.version(), scene.version());
        String category = query.requireCategoryCode(input.category());
        long next = CatalogRules.nextVersion(scene.version());
        var update = new ScenarioEntity();
        update.setId(id);
        update.setName(name);
        update.setCategory(category);
        if (input.defaults() != null)
            update.setDefaultsJson(
                    parameters.encode(
                            input.defaults(),
                            scene.contract().defaults().extras(),
                            mapper.historical(id)));
        update.setUpdatedAt(writes.now());
        update.setUpdatedBy(actor);
        update.setVersion(next);
        mapper.updateById(update);
        writes.audit(
                actor,
                "ALGO_SCENARIO",
                id,
                "SCENARIO_UPDATE",
                context,
                Map.of(
                        "code",
                        scene.scenarioCode(),
                        "name",
                        name,
                        "category",
                        category,
                        "beforeVersion",
                        scene.version(),
                        "afterVersion",
                        Long.toString(next)));
        return query.scene(id);
    }

    @Override
    public ScenarioVo enable(
            String idValue, String version, boolean enabled, AuditContextDto context) {
        long id = CatalogRules.id(idValue);
        long actor = writes.actorForWrite();
        var scene = query.lockScene(id);
        CatalogRules.expectVersion(version, scene.version());
        if (enabled != scene.enabled()) {
            long next = CatalogRules.nextVersion(scene.version());
            var update = new ScenarioEntity();
            update.setId(id);
            update.setEnabled(enabled);
            update.setUpdatedAt(writes.now());
            update.setUpdatedBy(actor);
            update.setVersion(next);
            mapper.updateById(update);
            writes.audit(
                    actor,
                    "ALGO_SCENARIO",
                    id,
                    enabled ? "SCENARIO_ENABLE" : "SCENARIO_DISABLE",
                    context,
                    Map.of(
                            "code", scene.scenarioCode(),
                            "beforeVersion", scene.version(),
                            "afterVersion", Long.toString(next)));
        }
        return query.scene(id);
    }

    @Override
    public void delete(String idValue, String expected, AuditContextDto context) {
        long id = CatalogRules.id(idValue);
        long actor = writes.actorForWrite();
        var scene = query.lockScene(id);
        if (!scene.version().equals(expected))
            throw BusinessException.error(ErrorCode.PRECONDITION_FAILED);
        if (mapper.occupied(id)) throw BusinessException.error(ErrorCode.SCENARIO_IN_USE);
        try {
            if (mapper.historical(id)) mapper.archive(id, actor);
            else mapper.deleteById(id);
        } catch (DataIntegrityViolationException ex) {
            // Existing installations may retain foreign keys from historical scene records.
            if (ex.getMostSpecificCause() instanceof SQLException sql
                    && (sql.getErrorCode() == 1451 || "23503".equals(sql.getSQLState()))) {
                throw BusinessException.error(ErrorCode.SCENARIO_IN_USE);
            }
            throw ex;
        }
        writes.audit(
                actor,
                "ALGO_SCENARIO",
                id,
                "SCENARIO_DELETE",
                context,
                Map.of("code", scene.scenarioCode(), "name", scene.name()));
    }
}
