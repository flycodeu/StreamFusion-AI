package com.streamfusion.platform.algorithm.catalog;

import com.streamfusion.platform.audit.pojo.dto.AuditContextDto;
import com.streamfusion.platform.common.exception.BusinessException;
import com.streamfusion.platform.common.exception.ErrorCode;
import com.streamfusion.platform.common.pojo.vo.PageResultVo;
import java.util.Map;
import lombok.RequiredArgsConstructor;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
@Transactional(isolation = Isolation.READ_COMMITTED)
public class ScenarioCategoryService {
    private final CatalogRepository repo;

    @Transactional(readOnly = true)
    public PageResultVo<CatalogModels.Category> list(String keyword, int page, int size) {
        return repo.categories(keyword, page, size);
    }

    @Transactional(readOnly = true)
    public CatalogModels.Category get(String id) {
        return repo.category(CatalogRules.id(id));
    }

    public CatalogModels.Category create(
            CatalogModels.CreateCategory input, AuditContextDto context) {
        String code = CatalogRules.categoryCode(input.code(), "code");
        String name = CatalogRules.name(input.name());
        long actor = repo.actorForWrite();
        long id = repo.newId();
        try {
            repo.update(
                    "INSERT INTO algo_scenario_category(id,code,name,version) VALUES (?,?,?,0)",
                    id,
                    code,
                    name);
        } catch (DuplicateKeyException e) {
            throw BusinessException.error(ErrorCode.CONFLICT);
        }
        repo.audit(
                actor,
                "ALGO_SCENARIO_CATEGORY",
                id,
                "SCENARIO_CATEGORY_CREATE",
                context,
                Map.of("code", code, "name", name));
        return repo.category(id);
    }

    public CatalogModels.Category rename(
            String idValue, CatalogModels.UpdateCategory input, AuditContextDto context) {
        long id = CatalogRules.id(idValue);
        String name = CatalogRules.name(input.name());
        long actor = repo.actorForWrite();
        var category = repo.lockCategory(id);
        CatalogRules.expectVersion(input.version(), category.version());
        long next = CatalogRules.nextVersion(category.version());
        try {
            repo.update(
                    "UPDATE algo_scenario_category SET name=?,version=? WHERE id=?",
                    name,
                    next,
                    id);
        } catch (DuplicateKeyException e) {
            throw BusinessException.error(ErrorCode.CONFLICT);
        }
        repo.audit(
                actor,
                "ALGO_SCENARIO_CATEGORY",
                id,
                "SCENARIO_CATEGORY_UPDATE",
                context,
                Map.of(
                        "code",
                        category.code(),
                        "name",
                        name,
                        "beforeVersion",
                        category.version(),
                        "afterVersion",
                        Long.toString(next)));
        return repo.category(id);
    }

    public void delete(String idValue, String version, AuditContextDto context) {
        long id = CatalogRules.id(idValue);
        long actor = repo.actorForWrite();
        var category = repo.lockCategory(id);
        if (!category.version().equals(version))
            throw BusinessException.error(ErrorCode.PRECONDITION_FAILED);
        if (category.usageCount() != 0) throw BusinessException.error(ErrorCode.CATEGORY_IN_USE);
        repo.update("DELETE FROM algo_scenario_category WHERE id=?", id);
        repo.audit(
                actor,
                "ALGO_SCENARIO_CATEGORY",
                id,
                "SCENARIO_CATEGORY_DELETE",
                context,
                Map.of("code", category.code(), "name", category.name()));
    }
}
