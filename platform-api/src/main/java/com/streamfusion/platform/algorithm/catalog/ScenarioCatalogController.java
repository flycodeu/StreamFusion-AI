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
@Tag(name = "场景管理")
@ModuleAccess("algorithm_catalog")
@RequestMapping("/algorithm/scenarios")
public class ScenarioCatalogController {
    private final ScenarioCatalogService service;

    @GetMapping
    public R<PageResultVo<CatalogModels.Scene>> list(
            @RequestParam(required = false) String keyword,
            @RequestParam(required = false) String category,
            @RequestParam(required = false) Boolean enabled,
            @RequestParam(defaultValue = "1") int page,
            @RequestParam(defaultValue = "20") int size) {
        return R.success(service.list(keyword, category, enabled, page, size));
    }

    @GetMapping("/{id}")
    public R<CatalogModels.Scene> get(@PathVariable String id, HttpServletResponse response) {
        return scene(service.get(id), response);
    }

    @GetMapping("/category-options")
    public R<PageResultVo<CatalogModels.CategoryOption>> categoryOptions(
            @RequestParam(required = false) String keyword,
            @RequestParam(defaultValue = "1") int page,
            @RequestParam(defaultValue = "20") int size) {
        return R.success(service.categoryOptions(keyword, page, size));
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    public R<CatalogModels.Scene> create(
            @RequestBody CatalogModels.CreateScene input,
            HttpServletRequest request,
            HttpServletResponse response) {
        var value = service.create(input, AuditContextDto.from(request));
        response.setHeader(
                HttpHeaders.LOCATION,
                request.getContextPath() + "/algorithm/scenarios/" + value.id());
        return scene(value, response);
    }

    @PutMapping("/{id}")
    public R<CatalogModels.Scene> update(
            @PathVariable String id,
            @RequestBody CatalogModels.UpdateScene input,
            HttpServletRequest request,
            HttpServletResponse response) {
        return scene(service.update(id, input, AuditContextDto.from(request)), response);
    }

    @PostMapping("/{id}/enable")
    public R<CatalogModels.Scene> enable(
            @PathVariable String id,
            @RequestBody CatalogModels.Edit input,
            HttpServletRequest request,
            HttpServletResponse response) {
        return scene(
                service.enable(id, input.version(), true, AuditContextDto.from(request)), response);
    }

    @PostMapping("/{id}/disable")
    public R<CatalogModels.Scene> disable(
            @PathVariable String id,
            @RequestBody CatalogModels.Edit input,
            HttpServletRequest request,
            HttpServletResponse response) {
        return scene(
                service.enable(id, input.version(), false, AuditContextDto.from(request)),
                response);
    }

    @DeleteMapping("/{id}")
    public R<Void> delete(
            @PathVariable String id,
            @RequestHeader(name = HttpHeaders.IF_MATCH, required = false) String version,
            HttpServletRequest request) {
        service.delete(id, VersionHeader.require(version), AuditContextDto.from(request));
        return R.success();
    }

    private static R<CatalogModels.Scene> scene(
            CatalogModels.Scene value, HttpServletResponse response) {
        response.setHeader(HttpHeaders.ETAG, VersionHeader.quote(value.version()));
        return R.success(value);
    }
}
