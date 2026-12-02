package com.streamfusion.platform.algorithm.catalog;

import com.streamfusion.platform.audit.pojo.dto.AuditContextDto;
import com.streamfusion.platform.common.exception.BusinessException;
import com.streamfusion.platform.common.exception.ErrorCode;
import com.streamfusion.platform.common.pojo.vo.PageResultVo;
import java.sql.SQLException;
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
public class ScenarioCatalogService {
    private final CatalogRepository repo;

    @Transactional(readOnly = true)
    public PageResultVo<CatalogModels.Scene> list(
            String keyword, String category, Boolean enabled, int page, int size) {
        return repo.list(keyword, category, enabled, page, size);
    }

    @Transactional(readOnly = true)
    public PageResultVo<CatalogModels.CategoryOption> categoryOptions(
            String keyword, int page, int size) {
        return repo.categoryOptions(keyword, page, size);
    }

    @Transactional(readOnly = true)
    public CatalogModels.Scene get(String id) {
        return repo.scene(CatalogRules.id(id));
    }

    public CatalogModels.Scene create(CatalogModels.CreateScene input, AuditContextDto context) {
        String code = CatalogRules.code(input.scenarioCode());
        String name = CatalogRules.name(input.name());
        long actor = repo.actorForWrite();
        String category = repo.requireCategoryCode(input.category());
        long id = repo.newId();
        var now = repo.now();
        try {
            repo.update(
                    """
                INSERT INTO algo_scenario(id,scenario_code,name,category,enabled,version,created_by,updated_by,created_at,updated_at)
                VALUES (?,?,?,?,TRUE,0,?,?,?,?)
                """,
                    id,
                    code,
                    name,
                    category,
                    actor,
                    actor,
                    now,
                    now);
        } catch (DuplicateKeyException ex) {
            throw BusinessException.error(ErrorCode.CONFLICT);
        }
        repo.audit(
                actor,
                "ALGO_SCENARIO",
                id,
                "SCENARIO_CREATE",
                context,
                Map.of("code", code, "name", name, "category", category));
        return repo.scene(id);
    }

    public CatalogModels.Scene update(
            String idValue, CatalogModels.UpdateScene input, AuditContextDto context) {
        String name = CatalogRules.name(input.name());
        long id = CatalogRules.id(idValue);
        long actor = repo.actorForWrite();
        var scene = repo.lockScene(id);
        CatalogRules.expectVersion(input.version(), scene.version());
        String category = repo.requireCategoryCode(input.category());
        long next = CatalogRules.nextVersion(scene.version());
        repo.update(
                "UPDATE algo_scenario SET name=?,category=?,version=?,updated_by=?,updated_at=? WHERE id=?",
                name,
                category,
                next,
                actor,
                repo.now(),
                id);
        repo.audit(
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
        return repo.scene(id);
    }

    public CatalogModels.Scene enable(
            String idValue, String version, boolean enabled, AuditContextDto context) {
        long id = CatalogRules.id(idValue);
        long actor = repo.actorForWrite();
        var scene = repo.lockScene(id);
        CatalogRules.expectVersion(version, scene.version());
        if (enabled != scene.enabled()) {
            long next = CatalogRules.nextVersion(scene.version());
            repo.update(
                    "UPDATE algo_scenario SET enabled=?,version=?,updated_by=?,updated_at=? WHERE id=?",
                    enabled,
                    next,
                    actor,
                    repo.now(),
                    id);
            repo.audit(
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
        return repo.scene(id);
    }

    public void delete(String idValue, String expected, AuditContextDto context) {
        long id = CatalogRules.id(idValue);
        long actor = repo.actorForWrite();
        var scene = repo.lockScene(id);
        if (!scene.version().equals(expected))
            throw BusinessException.error(ErrorCode.PRECONDITION_FAILED);
        try {
            repo.update("DELETE FROM algo_scenario WHERE id=?", id);
        } catch (DataIntegrityViolationException ex) {
            // Existing installations may retain foreign keys from historical scene records.
            if (ex.getMostSpecificCause() instanceof SQLException sql
                    && (sql.getErrorCode() == 1451 || "23503".equals(sql.getSQLState()))) {
                throw BusinessException.error(ErrorCode.SCENARIO_IN_USE);
            }
            throw ex;
        }
        repo.audit(
                actor,
                "ALGO_SCENARIO",
                id,
                "SCENARIO_DELETE",
                context,
                Map.of("code", scene.scenarioCode(), "name", scene.name()));
    }
}
