package com.streamfusion.platform.algorithm.catalog.service.impl;

import com.streamfusion.platform.algorithm.catalog.mapper.ScenarioCategoryMapper;
import com.streamfusion.platform.algorithm.catalog.pojo.dto.CatalogPageQueryDto;
import com.streamfusion.platform.algorithm.catalog.pojo.dto.CategoryCreateDto;
import com.streamfusion.platform.algorithm.catalog.pojo.dto.CategoryUpdateDto;
import com.streamfusion.platform.algorithm.catalog.pojo.entity.ScenarioCategoryEntity;
import com.streamfusion.platform.algorithm.catalog.pojo.vo.ScenarioCategoryVo;
import com.streamfusion.platform.algorithm.catalog.service.ScenarioCategoryService;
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
public class ScenarioCategoryServiceImpl implements ScenarioCategoryService {
    private final CatalogWriteContext writes;
    private final CatalogQueryService query;
    private final ScenarioCategoryMapper mapper;

    @Transactional(readOnly = true)
    @Override
    public PageResultVo<ScenarioCategoryVo> list(CatalogPageQueryDto filter) {
        return query.categories(filter);
    }

    @Transactional(readOnly = true)
    @Override
    public ScenarioCategoryVo get(String id) {
        return query.category(CatalogRules.id(id));
    }

    @Override
    public ScenarioCategoryVo create(CategoryCreateDto input, AuditContextDto context) {
        String code = CatalogRules.categoryCode(input.code(), "code");
        String name = CatalogRules.name(input.name());
        long actor = writes.actorForWrite();
        long id = writes.newId();
        try {
            var row = new ScenarioCategoryEntity();
            row.setId(id);
            row.setName(name);
            row.setVersion(0L);
            row.setCode(code);
            mapper.insert(row);
        } catch (DuplicateKeyException e) {
            throw BusinessException.error(ErrorCode.CONFLICT);
        }
        writes.audit(
                actor,
                "ALGO_SCENARIO_CATEGORY",
                id,
                "SCENARIO_CATEGORY_CREATE",
                context,
                Map.of("code", code, "name", name));
        return query.category(id);
    }

    @Override
    public ScenarioCategoryVo rename(
            String idValue, CategoryUpdateDto input, AuditContextDto context) {
        long id = CatalogRules.id(idValue);
        String name = CatalogRules.name(input.name());
        long actor = writes.actorForWrite();
        var category = query.lockCategory(id);
        CatalogRules.expectVersion(input.version(), category.version());
        long next = CatalogRules.nextVersion(category.version());
        try {
            var update = new ScenarioCategoryEntity();
            update.setId(id);
            update.setName(name);
            update.setVersion(next);
            mapper.updateById(update);
        } catch (DuplicateKeyException e) {
            throw BusinessException.error(ErrorCode.CONFLICT);
        }
        writes.audit(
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
        return query.category(id);
    }

    @Override
    public void delete(String idValue, String version, AuditContextDto context) {
        long id = CatalogRules.id(idValue);
        long actor = writes.actorForWrite();
        var category = query.lockCategory(id);
        if (!category.version().equals(version))
            throw BusinessException.error(ErrorCode.PRECONDITION_FAILED);
        if (category.usageCount() != 0) throw BusinessException.error(ErrorCode.CATEGORY_IN_USE);
        mapper.deleteById(id);
        writes.audit(
                actor,
                "ALGO_SCENARIO_CATEGORY",
                id,
                "SCENARIO_CATEGORY_DELETE",
                context,
                Map.of("code", category.code(), "name", category.name()));
    }
}
