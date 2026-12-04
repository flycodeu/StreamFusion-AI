package com.streamfusion.platform.algorithm.catalog.controller;

import com.streamfusion.platform.algorithm.catalog.pojo.dto.CatalogPageQueryDto;
import com.streamfusion.platform.algorithm.catalog.pojo.dto.CatalogVersionDto;
import com.streamfusion.platform.algorithm.catalog.pojo.dto.ScenarioCreateDto;
import com.streamfusion.platform.algorithm.catalog.pojo.dto.ScenarioQueryDto;
import com.streamfusion.platform.algorithm.catalog.pojo.dto.ScenarioUpdateDto;
import com.streamfusion.platform.algorithm.catalog.pojo.vo.CategoryOptionVo;
import com.streamfusion.platform.algorithm.catalog.pojo.vo.ScenarioContractVo;
import com.streamfusion.platform.algorithm.catalog.pojo.vo.ScenarioUsageVo;
import com.streamfusion.platform.algorithm.catalog.pojo.vo.ScenarioVo;
import com.streamfusion.platform.algorithm.catalog.service.ScenarioCatalogService;
import com.streamfusion.platform.algorithm.catalog.service.ScenarioParameterService;
import com.streamfusion.platform.audit.pojo.dto.AuditContextDto;
import com.streamfusion.platform.common.pojo.vo.PageResultVo;
import com.streamfusion.platform.common.response.R;
import com.streamfusion.platform.common.security.ModuleAccess;
import com.streamfusion.platform.common.web.VersionHeader;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.validation.Valid;
import java.util.Map;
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
@Tag(name = "场景管理")
@ModuleAccess("algorithm_catalog")
@RequestMapping("/algorithm/scenarios")
public class ScenarioCatalogController {
    private final ScenarioCatalogService service;

    private final ScenarioParameterService parameters;

    @GetMapping("/parameter-contracts")
    @Operation(summary = "查询可选的历史场景参数预设")
    public R<Map<String, ScenarioContractVo>> contracts() {
        return R.success(parameters.contracts());
    }

    @Operation(summary = "分页查询")
    @GetMapping
    public R<PageResultVo<ScenarioVo>> list(
            @ParameterObject @ModelAttribute ScenarioQueryDto filter) {
        return R.success(service.list(filter));
    }

    @GetMapping("/{id}/usage")
    @Operation(summary = "查询场景当前占用及历史引用")
    public R<ScenarioUsageVo> usage(
            @PathVariable String id, @ParameterObject @ModelAttribute CatalogPageQueryDto page) {
        return R.success(service.usage(id, page));
    }

    @Operation(summary = "查询详情")
    @GetMapping("/{id}")
    public R<ScenarioVo> get(@PathVariable String id, HttpServletResponse response) {
        return scene(service.get(id), response);
    }

    @Operation(summary = "查询可选分类")
    @GetMapping("/category-options")
    public R<PageResultVo<CategoryOptionVo>> categoryOptions(
            @ParameterObject @ModelAttribute CatalogPageQueryDto filter) {
        return R.success(service.categoryOptions(filter));
    }

    @Operation(summary = "新建")
    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    public R<ScenarioVo> create(
            @Valid @RequestBody ScenarioCreateDto input,
            HttpServletRequest request,
            HttpServletResponse response) {
        var value = service.create(input, AuditContextDto.from(request));
        response.setHeader(
                HttpHeaders.LOCATION,
                request.getContextPath() + "/algorithm/scenarios/" + value.id());
        return scene(value, response);
    }

    @Operation(summary = "更新场景")
    @PutMapping("/{id}")
    public R<ScenarioVo> update(
            @PathVariable String id,
            @Valid @RequestBody ScenarioUpdateDto input,
            HttpServletRequest request,
            HttpServletResponse response) {
        return scene(service.update(id, input, AuditContextDto.from(request)), response);
    }

    @Operation(summary = "启用场景")
    @PostMapping("/{id}/enable")
    public R<ScenarioVo> enable(
            @PathVariable String id,
            @RequestBody CatalogVersionDto input,
            HttpServletRequest request,
            HttpServletResponse response) {
        return scene(
                service.enable(id, input.version(), true, AuditContextDto.from(request)), response);
    }

    @Operation(summary = "停用场景")
    @PostMapping("/{id}/disable")
    public R<ScenarioVo> disable(
            @PathVariable String id,
            @RequestBody CatalogVersionDto input,
            HttpServletRequest request,
            HttpServletResponse response) {
        return scene(
                service.enable(id, input.version(), false, AuditContextDto.from(request)),
                response);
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

    private static R<ScenarioVo> scene(ScenarioVo value, HttpServletResponse response) {
        response.setHeader(HttpHeaders.ETAG, VersionHeader.quote(value.version()));
        return R.success(value);
    }
}
