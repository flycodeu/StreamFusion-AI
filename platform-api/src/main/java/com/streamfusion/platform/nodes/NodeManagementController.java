package com.streamfusion.platform.nodes;

import com.streamfusion.platform.audit.pojo.dto.AuditContextDto;
import com.streamfusion.platform.common.pojo.vo.PageResultVo;
import com.streamfusion.platform.common.response.R;
import com.streamfusion.platform.common.security.ModuleAccess;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import java.net.URI;
import lombok.RequiredArgsConstructor;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.*;

@Tag(name = "节点管理")
@Validated
@RestController
@RequestMapping("/nodes/registry")
@ModuleAccess("node_registry")
@RequiredArgsConstructor
public class NodeManagementController {
    private final NodeRegistry registry;
    private final NodeProfileService profiles;

    @Operation(summary = "查询节点档案和运行摘要")
    @GetMapping
    public R<PageResultVo<NodeRecord>> list(
            @RequestParam(defaultValue = "1") @Min(1) int page,
            @RequestParam(defaultValue = "20") @Min(1) @Max(100) int size,
            @RequestParam(required = false) @Size(max = 96) String keyword,
            @RequestParam(required = false) @Pattern(regexp = "ONLINE|OFFLINE|PENDING")
                    String state) {
        return R.success(registry.list(page, size, keyword, state));
    }

    @Operation(summary = "登记节点并签发接入凭据")
    @PostMapping
    public ResponseEntity<R<NodeProvisionVo>> create(
            @Valid @RequestBody NodeProfileInput input, HttpServletRequest request) {
        var provisioned = profiles.create(input, AuditContextDto.from(request));
        return ResponseEntity.created(URI.create("/nodes/registry/" + provisioned.node().nodeId()))
                .cacheControl(CacheControl.noStore())
                .body(R.success(provisioned));
    }

    @Operation(summary = "更新节点档案")
    @PutMapping("/{id}")
    public R<NodeRecord> update(
            @PathVariable String id,
            @Valid @RequestBody NodeProfileInput input,
            HttpServletRequest request) {
        return R.success(profiles.update(id, input, AuditContextDto.from(request)));
    }

    @Operation(summary = "删除节点档案")
    @DeleteMapping("/{id}")
    public R<Void> delete(@PathVariable String id, HttpServletRequest request) {
        profiles.delete(id, AuditContextDto.from(request));
        return R.success();
    }

    @Operation(summary = "重置并签发节点接入凭据")
    @PostMapping("/{id}/token/rotate")
    public ResponseEntity<R<NodeProvisionVo>> rotateToken(
            @PathVariable String id, HttpServletRequest request) {
        return ResponseEntity.ok()
                .cacheControl(CacheControl.noStore())
                .body(R.success(profiles.rotateToken(id, AuditContextDto.from(request))));
    }

    @Operation(summary = "探测已登记节点连通性")
    @PostMapping("/{id}/probe")
    public R<NodeProbeResponseVo> probe(@PathVariable String id, HttpServletRequest request) {
        return R.success(profiles.probe(id, AuditContextDto.from(request)));
    }

    @Operation(summary = "保存前测试节点地址连通性")
    @PostMapping("/probe")
    public R<NodeProbeResult> probeAddress(@Valid @RequestBody NodeProbeInput input) {
        return R.success(profiles.probeAddress(input));
    }

    @Operation(summary = "查看单个节点")
    @GetMapping("/{id}")
    public R<NodeRecord> detail(@PathVariable String id) {
        return R.success(registry.get(id));
    }
}
