package com.streamfusion.platform.system.watermark;

import com.streamfusion.platform.audit.pojo.dto.AuditContextDto;
import com.streamfusion.platform.common.response.R;
import com.streamfusion.platform.common.security.ModuleAccess;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/watermark")
@Tag(name = "平台水印")
@ModuleAccess("watermark")
@RequiredArgsConstructor
public class WatermarkController {
    private final WatermarkPolicyService policies;

    @GetMapping("/policy")
    @Operation(summary = "读取平台水印策略")
    public R<WatermarkPolicyService.Policy> policy() {
        return R.success(policies.settings());
    }

    @PutMapping("/policy")
    @Operation(summary = "按版本保存平台水印策略")
    public R<WatermarkPolicyService.Policy> save(
            @RequestBody WatermarkPolicyService.Command input, HttpServletRequest request) {
        return R.success(policies.save(input, AuditContextDto.from(request)));
    }
}
