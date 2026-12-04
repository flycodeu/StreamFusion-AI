package com.streamfusion.platform.algorithm.catalog.service.impl;

import com.streamfusion.platform.algorithm.catalog.mapper.ScenarioCategoryMapper;
import com.streamfusion.platform.algorithm.catalog.mapper.ScenarioMapper;
import com.streamfusion.platform.algorithm.catalog.pojo.dto.CatalogPageQueryDto;
import com.streamfusion.platform.algorithm.catalog.pojo.dto.ScenarioQueryDto;
import com.streamfusion.platform.algorithm.catalog.pojo.vo.CategoryOptionVo;
import com.streamfusion.platform.algorithm.catalog.pojo.vo.ScenarioCategoryVo;
import com.streamfusion.platform.algorithm.catalog.pojo.vo.ScenarioVo;
import com.streamfusion.platform.algorithm.catalog.service.ScenarioParameterService;
import com.streamfusion.platform.common.exception.BusinessException;
import com.streamfusion.platform.common.exception.ErrorCode;
import com.streamfusion.platform.common.pojo.vo.PageResultVo;
import com.streamfusion.platform.common.util.PlatformTime;
import com.streamfusion.platform.common.util.SqlPatterns;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

@Service
@RequiredArgsConstructor
class CatalogQueryService {
    private final ScenarioParameterService parameters;
    private final ScenarioMapper scenes;
    private final ScenarioCategoryMapper categories;

    private static String pattern(String input) {
        if (input == null || input.isBlank()) return null;
        if (CatalogRules.length(input) > 128) throw CatalogRules.invalid("keyword");
        return SqlPatterns.containsPattern(input.strip());
    }

    private static <T> T required(T value) {
        if (value == null) throw BusinessException.error(ErrorCode.NOT_FOUND);
        return value;
    }

    private ScenarioVo view(ScenarioMapper.SceneRow r) {
        return new ScenarioVo(
                r.id(),
                r.scenarioCode(),
                r.name(),
                r.category(),
                r.categoryName(),
                r.enabled(),
                r.version(),
                r.createdBy(),
                r.updatedBy(),
                PlatformTime.toInstant(r.createdAt()),
                PlatformTime.toInstant(r.updatedAt()),
                parameters.resolve(r.scenarioCode(), r.defaultsJson()));
    }

    ScenarioVo scene(long id) {
        return view(required(scenes.find(id)));
    }

    ScenarioVo lockScene(long id) {
        required(scenes.lockId(id));
        return scene(id);
    }

    String requireCategoryCode(String code) {
        String found = categories.lockCode(CatalogRules.categoryCode(code, "category"));
        if (found == null) throw CatalogRules.invalid("category");
        return found;
    }

    PageResultVo<ScenarioVo> list(ScenarioQueryDto filter) {
        var rows =
                scenes.list(
                        filter.toPage(),
                        pattern(filter.getKeyword()),
                        filter.getCategory() == null || filter.getCategory().isEmpty()
                                ? null
                                : CatalogRules.categoryCode(filter.getCategory(), "category"),
                        filter.getEnabled());
        return PageResultVo.from(rows, rows.getRecords().stream().map(this::view).toList());
    }

    ScenarioCategoryVo category(long id) {
        return required(categories.find(id));
    }

    ScenarioCategoryVo lockCategory(long id) {
        required(categories.lockId(id));
        return category(id);
    }

    PageResultVo<ScenarioCategoryVo> categories(CatalogPageQueryDto filter) {
        var rows = categories.list(filter.toPage(), pattern(filter.getKeyword()));
        return PageResultVo.from(rows, rows.getRecords());
    }

    PageResultVo<CategoryOptionVo> categoryOptions(CatalogPageQueryDto filter) {
        var rows = categories.options(filter.toPage(), pattern(filter.getKeyword()));
        return PageResultVo.from(rows, rows.getRecords());
    }
}
