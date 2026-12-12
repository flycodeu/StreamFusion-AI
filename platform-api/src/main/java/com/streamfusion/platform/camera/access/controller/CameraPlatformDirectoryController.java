package com.streamfusion.platform.camera.access.controller;

import com.streamfusion.platform.camera.access.service.CameraPlatformDirectoryService;
import com.streamfusion.platform.camera.driver.spi.CameraAdapterException;
import com.streamfusion.platform.common.exception.BusinessException;
import com.streamfusion.platform.common.exception.ErrorCode;
import com.streamfusion.platform.common.response.R;
import com.streamfusion.platform.common.security.ModuleAccess;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/camera-access/platform-regions")
@ModuleAccess("camera")
@Tag(name = "海康平台目录")
@RequiredArgsConstructor
public class CameraPlatformDirectoryController {
    private final CameraPlatformDirectoryService service;

    @PostMapping
    @Operation(summary = "按父节点分页读取平台区域目录")
    public R<CameraPlatformDirectoryService.Regions> regions(
            @RequestBody CameraPlatformDirectoryService.Query query) {
        try {
            return R.success(service.regions(query));
        } catch (CameraAdapterException ex) {
            throw BusinessException.error(mapErrorCode(ex.reasonCode())).diagnosed(ex.reasonCode());
        }
    }

    private static ErrorCode mapErrorCode(String reasonCode) {
        if (reasonCode == null) return ErrorCode.CONFLICT;
        return switch (reasonCode) {
            case "TLS_VALIDATION_FAILED" -> ErrorCode.CAMERA_PLATFORM_TLS_FAILED;
            case "CONNECTION_TIMEOUT", "DISCOVERY_TIMEOUT" -> ErrorCode.CAMERA_PLATFORM_TIMEOUT;
            case "CONNECTION_FAILED" -> ErrorCode.CAMERA_PLATFORM_UNREACHABLE;
            case "AUTHENTICATION_FAILED" -> ErrorCode.CAMERA_PLATFORM_AUTH_FAILED;
            case "PLATFORM_API_REJECTED" -> ErrorCode.CAMERA_PLATFORM_REJECTED;
            case "DESTINATION_REJECTED", "DNS_REJECTED", "CREDENTIAL_ORIGIN_REJECTED" ->
                    ErrorCode.CAMERA_PLATFORM_NETWORK_BLOCKED;
            case "INVALID_PROTOCOL_RESPONSE",
                    "INVALID_JSON_RESPONSE",
                    "INVALID_HTTP_RESPONSE",
                    "PROTOCOL_NOT_SUPPORTED",
                    "UPSTREAM_HTTP_ERROR",
                    "REDIRECT_REJECTED" ->
                    ErrorCode.CAMERA_PLATFORM_PROTOCOL_ERROR;
            default -> ErrorCode.CONFLICT;
        };
    }
}
