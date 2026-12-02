package com.streamfusion.platform.camera.status.execution;

import com.streamfusion.platform.camera.status.query.CameraStatusCheckVo;
import com.streamfusion.platform.camera.status.query.CameraStatusHistoryService;
import com.streamfusion.platform.camera.status.query.CameraStatusQueryService;
import com.streamfusion.platform.camera.status.query.CameraStatusSnapshotVo;
import com.streamfusion.platform.common.exception.BusinessException;
import com.streamfusion.platform.common.exception.ErrorCode;
import com.streamfusion.platform.common.response.R;
import com.streamfusion.platform.common.security.ModuleAccess;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/** 单通道相机状态控制器，提供手动巡检触发、任务状态查询与分页留存历史读取。 */
@RestController
@Tag(name = "相机状态")
@RequiredArgsConstructor
@RequestMapping("/cameras/{cameraId}")
@ModuleAccess("camera")
public class CameraStatusController {
    private final CameraStatusService service;
    private final CameraStatusQueryService query;
    private final CameraStatusHistoryService history;

    @GetMapping("/status-checks")
    @Operation(summary = "分页读取码流分层检查记录与采样统计")
    public R<CameraStatusHistoryService.History> history(
            @PathVariable String cameraId,
            @org.springframework.web.bind.annotation.ModelAttribute
                    CameraStatusHistoryService.Query input) {
        return R.success(history.history(cameraId, input));
    }

    @GetMapping("/status")
    @Operation(summary = "读取授权通道分层状态")
    public R<CameraStatusSnapshotVo> status(@PathVariable String cameraId) {
        return R.success(query.status(cameraId));
    }

    @PostMapping("/status-checks")
    @Operation(summary = "触发指定码流的连接或媒体接收检查")
    @ResponseStatus(HttpStatus.ACCEPTED)
    public R<CameraStatusCheckVo> create(
            @PathVariable String cameraId,
            @RequestBody CameraStatusCheckCommand command,
            HttpServletRequest request) {
        var session = request.getSession(false);
        if (session == null) throw BusinessException.error(ErrorCode.UNAUTHORIZED);
        var receipt = service.createManual(cameraId, command, session.getId());
        service.dispatch(Long.parseLong(receipt.checkId()), session.getId());
        return R.success(receipt);
    }

    @GetMapping("/status-checks/{checkId}")
    @Operation(summary = "读取当前授权通道的单次检查回执")
    public R<CameraStatusCheckVo> check(
            @PathVariable String cameraId, @PathVariable String checkId) {
        return R.success(query.check(cameraId, checkId));
    }
}
