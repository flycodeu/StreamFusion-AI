package com.streamfusion.platform.algorithm.catalog;

import com.streamfusion.platform.audit.pojo.dto.AuditContextDto;
import com.streamfusion.platform.common.pojo.vo.PageResultVo;
import com.streamfusion.platform.common.response.R;
import com.streamfusion.platform.common.security.ModuleAccess;
import com.streamfusion.platform.common.web.VersionHeader;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;

@RestController
@RequiredArgsConstructor
@Tag(name = "场景分类管理")
@ModuleAccess("algorithm_category")
@RequestMapping("/algorithm/scenario-categories")
public class ScenarioCategoryController {
    private final ScenarioCategoryService service;

    @GetMapping
    public R<PageResultVo<CatalogModels.Category>> list(
            @RequestParam(required = false) String keyword,
            @RequestParam(defaultValue = "1") int page,
            @RequestParam(defaultValue = "20") int size) {
        return R.success(service.list(keyword, page, size));
    }

    @GetMapping("/{id}")
    public R<CatalogModels.Category> get(@PathVariable String id, HttpServletResponse response) {
        return category(service.get(id), response);
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    public R<CatalogModels.Category> create(
            @RequestBody CatalogModels.CreateCategory input,
            HttpServletRequest request,
            HttpServletResponse response) {
        var created = service.create(input, AuditContextDto.from(request));
        response.setHeader(
                HttpHeaders.LOCATION,
                request.getContextPath() + "/algorithm/scenario-categories/" + created.id());
        return category(created, response);
    }

    @PutMapping("/{id}")
    public R<CatalogModels.Category> rename(
            @PathVariable String id,
            @RequestBody CatalogModels.UpdateCategory input,
            HttpServletRequest request,
            HttpServletResponse response) {
        return category(service.rename(id, input, AuditContextDto.from(request)), response);
    }

    @DeleteMapping("/{id}")
    public R<Void> delete(
            @PathVariable String id,
            @RequestHeader(name = HttpHeaders.IF_MATCH, required = false) String version,
            HttpServletRequest request) {
        service.delete(id, VersionHeader.require(version), AuditContextDto.from(request));
        return R.success();
    }

    private static R<CatalogModels.Category> category(
            CatalogModels.Category category, HttpServletResponse response) {
        response.setHeader(HttpHeaders.ETAG, VersionHeader.quote(category.version()));
        return R.success(category);
    }
}
