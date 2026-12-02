package com.streamfusion.platform.monitor.overview.controller;

import com.streamfusion.platform.common.exception.BusinessException;
import com.streamfusion.platform.common.exception.ErrorCode;
import com.streamfusion.platform.common.exception.details.ValidationDetails;
import com.streamfusion.platform.common.response.R;
import com.streamfusion.platform.common.security.ModuleAccess;
import com.streamfusion.platform.monitor.overview.pojo.vo.MonitorOverviewVo;
import com.streamfusion.platform.monitor.overview.service.MonitorOverviewService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import java.util.List;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@Tag(name = "监控总览")
@RestController
@RequestMapping("/monitor/overview")
@RequiredArgsConstructor
@ModuleAccess("monitor_overview")
public class MonitorOverviewController {
    private final MonitorOverviewService overviewService;

    @GetMapping
    @Operation(summary = "读取监控总览聚合数据（按当前账号子模块权限分块裁剪）")
    public R<MonitorOverviewVo> overview(@RequestParam(defaultValue = "7") int days) {
        if (days != 7 && days != 14) {
            throw BusinessException.error(
                    ErrorCode.VALIDATION_ERROR,
                    new ValidationDetails(List.of(ValidationDetails.FieldError.invalid("days"))));
        }
        return R.success(overviewService.overview(days));
    }
}
