package com.streamfusion.platform.algorithm.catalog.controller;

import com.streamfusion.platform.algorithm.catalog.pojo.dto.CatalogPageQueryDto;
import com.streamfusion.platform.algorithm.catalog.pojo.dto.CategoryCreateDto;
import com.streamfusion.platform.algorithm.catalog.pojo.dto.CategoryUpdateDto;
import com.streamfusion.platform.algorithm.catalog.pojo.vo.ScenarioCategoryVo;
import com.streamfusion.platform.algorithm.catalog.service.ScenarioCategoryService;
import com.streamfusion.platform.audit.pojo.dto.AuditContextDto;
import com.streamfusion.platform.common.pojo.vo.PageResultVo;
import com.streamfusion.platform.common.response.R;
import com.streamfusion.platform.common.security.ModuleAccess;
import com.streamfusion.platform.common.web.VersionHeader;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import lombok.RequiredArgsConstructor;
import org.springdoc.core.annotations.ParameterObject;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.ModelAttribute;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequiredArgsConstructor
@Tag(name = "场景分类管理")
@ModuleAccess("algorithm_category")
@RequestMapping("/algorithm/scenario-categories")
public class ScenarioCategoryController {
    private final ScenarioCategoryService service;

    @Operation(summary = "分页查询")
    @GetMapping
    public R<PageResultVo<ScenarioCategoryVo>> list(
            @ParameterObject @ModelAttribute CatalogPageQueryDto filter) {
        return R.success(service.list(filter));
    }

    @Operation(summary = "查询详情")
    @GetMapping("/{id}")
    public R<ScenarioCategoryVo> get(@PathVariable String id, HttpServletResponse response) {
        return category(service.get(id), response);
    }

    @Operation(summary = "新建")
    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    public R<ScenarioCategoryVo> create(
            @RequestBody CategoryCreateDto input,
            HttpServletRequest request,
            HttpServletResponse response) {
        var created = service.create(input, AuditContextDto.from(request));
        response.setHeader(
                HttpHeaders.LOCATION,
                request.getContextPath() + "/algorithm/scenario-categories/" + created.id());
        return category(created, response);
    }

    @Operation(summary = "修改分类名称")
    @PutMapping("/{id}")
    public R<ScenarioCategoryVo> rename(
            @PathVariable String id,
            @RequestBody CategoryUpdateDto input,
            HttpServletRequest request,
            HttpServletResponse response) {
        return category(service.rename(id, input, AuditContextDto.from(request)), response);
    }

    @Operation(summary = "删除")
    @DeleteMapping("/{id}")
    public R<Void> delete(
            @PathVariable String id,
            @RequestHeader(name = HttpHeaders.IF_MATCH, required = false) String version,
            HttpServletRequest request) {
        service.delete(id, VersionHeader.require(version), AuditContextDto.from(request));
        return R.success();
    }

    private static R<ScenarioCategoryVo> category(
            ScenarioCategoryVo category, HttpServletResponse response) {
        response.setHeader(HttpHeaders.ETAG, VersionHeader.quote(category.version()));
        return R.success(category);
    }
}
