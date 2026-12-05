package com.streamfusion.platform.monitor.onlineuser.controller;

import com.streamfusion.platform.audit.pojo.dto.AuditContextDto;
import com.streamfusion.platform.common.pojo.vo.PageResultVo;
import com.streamfusion.platform.common.response.R;
import com.streamfusion.platform.common.security.ModuleAccess;
import com.streamfusion.platform.common.web.VersionHeader;
import com.streamfusion.platform.monitor.onlineuser.pojo.dto.BatchForceLogoutDto;
import com.streamfusion.platform.monitor.onlineuser.pojo.dto.OnlineUserQueryDto;
import com.streamfusion.platform.monitor.onlineuser.pojo.vo.BatchForceLogoutResultVo;
import com.streamfusion.platform.monitor.onlineuser.pojo.vo.OnlineUserVo;
import com.streamfusion.platform.monitor.onlineuser.service.OnlineUserService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;
import org.springdoc.core.annotations.ParameterObject;
import org.springframework.http.HttpHeaders;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.ModelAttribute;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@Tag(name = "在线用户")
@RestController
@RequiredArgsConstructor
@RequestMapping("/monitor/online-users")
@ModuleAccess("online_user")
public class OnlineUserController {
    private final OnlineUserService service;

    @Operation(summary = "分页查询当前在线用户会话")
    @GetMapping("/page")
    public R<PageResultVo<OnlineUserVo>> page(
            @ParameterObject @ModelAttribute OnlineUserQueryDto query) {
        return R.success(service.page(query));
    }

    @Operation(summary = "强制下线单个在线账号（本人与超级管理员受保护）")
    @PostMapping("/{userId}/force-logout")
    public R<Void> forceLogout(
            @PathVariable String userId,
            @RequestHeader(value = HttpHeaders.IF_MATCH, required = false) String ifMatch,
            HttpServletRequest request) {
        service.forceLogout(userId, VersionHeader.require(ifMatch), AuditContextDto.from(request));
        return R.success();
    }

    @Operation(summary = "批量强制下线在线账号（单次最多50个）")
    @PostMapping("/batch-force-logout")
    public R<BatchForceLogoutResultVo> batchForceLogout(
            @RequestBody BatchForceLogoutDto input, HttpServletRequest request) {
        return R.success(service.batchForceLogout(input, AuditContextDto.from(request)));
    }
}
