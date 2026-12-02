package com.streamfusion.platform.camera.access.controller;

import com.fasterxml.jackson.annotation.JsonAnySetter;
import com.streamfusion.platform.audit.pojo.dto.AuditContextDto;
import com.streamfusion.platform.camera.access.model.CameraConnection;
import com.streamfusion.platform.camera.access.model.CameraScanRequest;
import com.streamfusion.platform.camera.access.model.ImportSelection;
import com.streamfusion.platform.camera.access.service.*;
import com.streamfusion.platform.camera.source.CameraSourceRules;
import com.streamfusion.platform.common.exception.BusinessException;
import com.streamfusion.platform.common.exception.ErrorCode;
import com.streamfusion.platform.common.pojo.vo.PageResultVo;
import com.streamfusion.platform.common.response.R;
import com.streamfusion.platform.common.security.ModuleAccess;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.util.List;
import java.util.Map;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;

/** 相机接入控制层，提供网段扫描、设备发现、目录导入及后台整批导入接口。 */
@RestController
@RequiredArgsConstructor
@RequestMapping("/camera-access")
@ModuleAccess("camera")
@Tag(name = "相机接入")
public class CameraAccessController {
    private final CameraAccessJobsService jobs;
    private final CameraAccessWorker worker;
    private final CameraBulkImportService bulk;

    @Schema(description = "平台目录批量导入请求")
    public record BulkImportRequest(
            @Schema(description = "目录任务当前版本") String version,
            @Schema(description = "目标视频组ID（为空表示待归档）") String groupId,
            @Schema(description = "影响预览确认令牌") String confirmation,
            @Schema(description = "幂等请求键") String clientRequestId) {}

    @Schema(description = "连接设备并获取有界通道目录")
    public record ConnectRequest(String clientRequestId, CameraConnection connection) {
        @Override
        public String toString() {
            return "ConnectRequest[redacted]";
        }
    }

    @Schema(description = "确认选择的发现通道与码流")
    public record ImportRequest(
            String version,
            List<ImportSelection.Selection> selections,
            String groupId,
            String confirmation,
            String clientRequestId,
            @Schema(description = "绑定到已有设备的ID") String targetDeviceId,
            @Schema(description = "已有设备的编辑版本") String targetDeviceVersion,
            @Schema(description = "复用的通道ID；省略时在设备下登记新通道") String targetChannelId,
            @Schema(description = "复用通道的编辑版本") String targetChannelVersion) {
        @JsonAnySetter
        void rejectUnknown(String field, Object value) {
            throw BusinessException.error(ErrorCode.VALIDATION_ERROR);
        }

        ImportSelection selection() {
            var target =
                    targetDeviceId == null
                                    && targetDeviceVersion == null
                                    && targetChannelId == null
                                    && targetChannelVersion == null
                            ? null
                            : new ImportSelection.Target(
                                    targetDeviceId,
                                    targetDeviceVersion,
                                    targetChannelId,
                                    targetChannelVersion);
            return new ImportSelection(selections, groupId, confirmation, target);
        }
    }

    @PostMapping("/scan-jobs")
    @ResponseStatus(HttpStatus.ACCEPTED)
    @Operation(summary = "提交网段端口扫描任务")
    public R<Map<String, Object>> scan(
            @RequestBody CameraScanRequest input,
            HttpServletRequest request,
            HttpServletResponse response) {
        Map<String, Object> result = jobs.createScan(input, session(request));
        String id = result.get("jobId").toString();
        if ("QUEUED".equals(result.get("status"))) worker.submit(Long.parseLong(id));
        response.setHeader("Location", request.getContextPath() + "/camera-access/jobs/" + id);
        return R.success(result);
    }

    @GetMapping("/options")
    @Operation(summary = "获取可用接入方式与服务状态")
    public R<Map<String, Object>> options() {
        return R.success(jobs.options());
    }

    @PostMapping("/jobs")
    @ResponseStatus(HttpStatus.ACCEPTED)
    @Operation(summary = "提交设备发现或流地址解析任务")
    public R<Map<String, Object>> create(
            @RequestBody ConnectRequest input,
            HttpServletRequest request,
            HttpServletResponse response) {
        if (input == null || input.connection() == null) throw CameraSourceRules.invalid();
        Map<String, Object> result =
                jobs.create(input.clientRequestId(), input.connection(), session(request));
        String id = result.get("jobId").toString();
        if ("QUEUED".equals(result.get("status"))) worker.submit(Long.parseLong(id));
        response.setHeader("Location", request.getContextPath() + "/camera-access/jobs/" + id);
        return R.success(result);
    }

    @GetMapping("/jobs/{id}")
    @Operation(summary = "查询设备发现任务详情")
    public R<Map<String, Object>> read(@PathVariable String id, HttpServletRequest request) {
        return R.success(jobs.read(id, session(request)));
    }

    @GetMapping("/jobs")
    @Operation(summary = "分页查询当前会话的批量导入任务")
    public R<PageResultVo<Map<String, Object>>> list(
            @RequestParam(defaultValue = "BULK_IMPORT") String kind,
            @RequestParam(defaultValue = "1") int page,
            @RequestParam(defaultValue = "20") int size,
            HttpServletRequest request) {
        return R.success(bulk.list(kind, page, size, session(request)));
    }

    @GetMapping("/jobs/{id}/import-items")
    @Operation(summary = "分页查询批量导入逐项结果")
    public R<PageResultVo<Map<String, Object>>> items(
            @PathVariable String id,
            @RequestParam(required = false) String status,
            @RequestParam(defaultValue = "1") int page,
            @RequestParam(defaultValue = "100") int size,
            HttpServletRequest request) {
        return R.success(bulk.items(id, status, page, size, session(request)));
    }

    @PostMapping("/jobs/{id}/bulk-import-preview")
    @Operation(summary = "预览平台目录批量导入影响")
    public R<Map<String, Object>> bulkPreview(
            @PathVariable String id,
            @RequestBody BulkImportRequest input,
            HttpServletRequest request) {
        if (input == null || input.version() == null) throw CameraSourceRules.invalid();
        return R.success(bulk.preview(id, input.version(), input.groupId(), session(request)));
    }

    @PostMapping("/jobs/{id}/bulk-import")
    @ResponseStatus(HttpStatus.ACCEPTED)
    @Operation(summary = "启动平台目录后台批量导入")
    public R<Map<String, Object>> bulkStart(
            @PathVariable String id,
            @RequestBody BulkImportRequest input,
            HttpServletRequest request,
            HttpServletResponse response) {
        if (input == null || input.version() == null) throw CameraSourceRules.invalid();
        var result =
                bulk.start(
                        id,
                        input.version(),
                        input.groupId(),
                        input.confirmation(),
                        input.clientRequestId(),
                        session(request),
                        AuditContextDto.from(request));
        if ("QUEUED".equals(result.get("status"))) worker.submit(Long.parseLong(id));
        response.setHeader("Location", request.getContextPath() + "/camera-access/jobs/" + id);
        return R.success(result);
    }

    @PostMapping("/jobs/{id}/cancel")
    @Operation(summary = "取消接入任务并清除暂存凭据")
    public R<Map<String, Object>> cancel(@PathVariable String id, HttpServletRequest request) {
        return R.success(jobs.cancel(id, session(request)));
    }

    @PostMapping("/jobs/{id}/import-preview")
    @Operation(summary = "预览所选通道导入影响")
    public R<Map<String, Object>> preview(
            @PathVariable String id, @RequestBody ImportRequest input, HttpServletRequest request) {
        validate(input);
        return R.success(jobs.preview(id, input.version(), input.selection(), session(request)));
    }

    @PostMapping("/jobs/{id}/import")
    @Operation(summary = "导入所选通道与码流")
    public R<Map<String, Object>> importSelected(
            @PathVariable String id, @RequestBody ImportRequest input, HttpServletRequest request) {
        validate(input);
        return R.success(
                jobs.importSelected(
                        id,
                        input.version(),
                        input.selection(),
                        input.clientRequestId(),
                        session(request),
                        AuditContextDto.from(request)));
    }

    private static void validate(ImportRequest input) {
        if (input == null
                || input.version() == null
                || input.selections() == null
                || input.selections().isEmpty()
                || input.selections().size() > 256) throw CameraSourceRules.invalid();
    }

    private static String session(HttpServletRequest request) {
        if (request.getSession(false) == null) throw CameraSourceRules.invalid();
        return request.getSession(false).getId();
    }
}
