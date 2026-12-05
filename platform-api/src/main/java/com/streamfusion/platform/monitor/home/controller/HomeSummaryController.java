package com.streamfusion.platform.monitor.home.controller;

import com.streamfusion.platform.common.response.R;
import com.streamfusion.platform.monitor.home.pojo.vo.HomeSummaryVo;
import com.streamfusion.platform.monitor.home.service.HomeSummaryService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@Tag(name = "首页工作台")
@RestController
@RequiredArgsConstructor
@RequestMapping("/home")
public class HomeSummaryController {
    private final HomeSummaryService service;

    @Operation(summary = "读取首页工作台聚合概况（按当前登录账号权限裁剪）")
    @GetMapping("/summary")
    public R<HomeSummaryVo> summary() {
        return R.success(service.summary());
    }
}
