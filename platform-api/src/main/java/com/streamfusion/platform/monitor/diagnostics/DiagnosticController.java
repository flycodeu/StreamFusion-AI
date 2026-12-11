package com.streamfusion.platform.monitor.diagnostics;

import com.streamfusion.platform.common.response.R;
import com.streamfusion.platform.common.security.ModuleAccess;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springdoc.core.annotations.ParameterObject;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/diagnostics")
@ModuleAccess("diagnostics")
@Tag(name = "诊断日志")
@RequiredArgsConstructor
public class DiagnosticController {
    private final DiagnosticQueryService service;

    @GetMapping("/events")
    @Operation(
            summary = "查询本机接口和相机检查诊断日志",
            description =
                    "按时间、请求标识或检查任务筛选，倒序游标分页，每页最多200条、跨度最多7天。首次扫描统计匹配记录，同一查询翻页复用统计。totalExact为false时，total表示匹配数的下限。每次扫描预算为16MiB及2秒。")
    public R<DiagnosticQueryService.Result> events(
            @ParameterObject @ModelAttribute DiagnosticQueryService.Query query) {
        return R.success(service.query(query));
    }
}
