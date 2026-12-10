package com.streamfusion.platform.algorithm.task.controller;

import com.streamfusion.platform.algorithm.task.mapper.TaskListMapper.CameraOption;
import com.streamfusion.platform.algorithm.task.pojo.dto.TaskConfigDto;
import com.streamfusion.platform.algorithm.task.pojo.dto.TaskEditDto;
import com.streamfusion.platform.algorithm.task.pojo.dto.TaskPublishDto;
import com.streamfusion.platform.algorithm.task.pojo.dto.TaskQueryDto;
import com.streamfusion.platform.algorithm.task.pojo.dto.TaskVersionDto;
import com.streamfusion.platform.algorithm.task.pojo.vo.TaskDetailVo;
import com.streamfusion.platform.algorithm.task.pojo.vo.TaskNodeOptionVo;
import com.streamfusion.platform.algorithm.task.pojo.vo.TaskOperationReceiptVo;
import com.streamfusion.platform.algorithm.task.pojo.vo.TaskOperationVo;
import com.streamfusion.platform.algorithm.task.pojo.vo.TaskPageVo;
import com.streamfusion.platform.algorithm.task.pojo.vo.TaskPublishedVersionVo;
import com.streamfusion.platform.algorithm.task.pojo.vo.TaskResultVo;
import com.streamfusion.platform.algorithm.task.pojo.vo.TaskRunVo;
import com.streamfusion.platform.algorithm.task.pojo.vo.TaskScenarioOptionVo;
import com.streamfusion.platform.algorithm.task.pojo.vo.TaskValidationVo;
import com.streamfusion.platform.algorithm.task.service.TaskService;
import com.streamfusion.platform.algorithm.task.service.TaskService.CameraOptionKind;
import com.streamfusion.platform.audit.pojo.dto.AuditContextDto;
import com.streamfusion.platform.common.pojo.dto.PageQueryDto;
import com.streamfusion.platform.common.pojo.vo.PageResultVo;
import com.streamfusion.platform.common.response.R;
import com.streamfusion.platform.common.security.ModuleAccess;
import com.streamfusion.platform.common.web.VersionHeader;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.validation.Valid;
import java.util.List;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springdoc.core.annotations.ParameterObject;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.ModelAttribute;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@Tag(name = "算法任务管理")
@RestController
@RequiredArgsConstructor
@RequestMapping("/algorithm")
@ModuleAccess("algorithm_task")
public class TaskController {
    private final TaskService service;

    @Operation(summary = "分页查询")
    @GetMapping("/tasks")
    public R<TaskPageVo> list(@ParameterObject @Valid @ModelAttribute TaskQueryDto filter) {
        return R.success(service.list(filter));
    }

    @Operation(summary = "查询有任务的相机和分组及其任务数量")
    @GetMapping("/tasks/camera-options")
    public R<PageResultVo<CameraOption>> cameraOptions(
            @RequestParam CameraOptionKind kind,
            @RequestParam(required = false) String parentId,
            @RequestParam(required = false) String keyword,
            @ParameterObject @Valid @ModelAttribute PageQueryDto page) {
        return R.success(service.cameraOptions(kind, parentId, keyword, page));
    }

    @Operation(summary = "查询可选场景")
    @GetMapping("/tasks/scenario-options")
    public R<List<TaskScenarioOptionVo>> scenes(
            @RequestParam(required = false) String keyword,
            @RequestParam(defaultValue = "1") int page,
            @RequestParam(defaultValue = "50") int size) {
        return R.success(service.scenes(keyword, page, size));
    }

    @Operation(summary = "查询候选节点")
    @GetMapping("/tasks/node-options")
    public R<List<TaskNodeOptionVo>> nodes() {
        return R.success(service.nodes());
    }

    @Operation(summary = "查询详情")
    @GetMapping("/tasks/{id}")
    public R<TaskDetailVo> get(@PathVariable long id) {
        return R.success(service.get(id));
    }

    @Operation(summary = "查询发布版本")
    @GetMapping("/tasks/{id}/versions")
    public R<List<TaskPublishedVersionVo>> versions(@PathVariable long id) {
        return R.success(service.versions(id));
    }

    @Operation(summary = "查询分配与运行回执")
    @GetMapping("/tasks/{id}/runs")
    public R<List<TaskRunVo>> runs(@PathVariable long id) {
        return R.success(service.runs(id));
    }

    @Operation(summary = "查询操作结果")
    @GetMapping("/operations/{id}")
    public R<TaskOperationVo> operation(@PathVariable UUID id) {
        return R.success(service.operation(id));
    }

    @Operation(summary = "查询历史检测结果")
    @GetMapping("/results")
    public R<PageResultVo<TaskResultVo>> results(
            @RequestParam(required = false) Long taskId,
            @RequestParam(defaultValue = "1") int page,
            @RequestParam(defaultValue = "20") int size) {
        return R.success(service.results(taskId, page, size));
    }

    @Operation(summary = "读取任务检测结果的标注图")
    @GetMapping("/results/{eventId}/images/annotated")
    public ResponseEntity<byte[]> resultImage(@PathVariable UUID eventId) {
        return service.resultImage(eventId);
    }

    @Operation(summary = "新建")
    @PostMapping("/tasks")
    @ResponseStatus(HttpStatus.CREATED)
    public R<TaskOperationReceiptVo> create(
            @RequestHeader("Idempotency-Key") UUID key,
            @Valid @RequestBody TaskConfigDto draft,
            HttpServletRequest req,
            HttpServletResponse res) {
        var receipt = service.create(key, draft, AuditContextDto.from(req));
        res.setHeader(
                HttpHeaders.LOCATION,
                req.getContextPath() + "/algorithm/tasks/" + receipt.taskId());
        return R.success(receipt);
    }

    @Operation(summary = "保存任务草稿")
    @PutMapping("/tasks/{id}/draft")
    public R<TaskOperationReceiptVo> edit(
            @PathVariable long id,
            @RequestHeader("Idempotency-Key") UUID key,
            @Valid @RequestBody TaskEditDto edit,
            HttpServletRequest req) {
        return R.success(service.edit(id, key, edit, AuditContextDto.from(req)));
    }

    @Operation(summary = "预检任务配置")
    @PostMapping("/tasks/{id}/validate")
    public R<TaskValidationVo> validate(@PathVariable long id) {
        return R.success(service.validate(id));
    }

    @Operation(summary = "发布任务版本")
    @PostMapping("/tasks/{id}/publish")
    public R<TaskOperationReceiptVo> publish(
            @PathVariable long id,
            @RequestHeader("Idempotency-Key") UUID key,
            @jakarta.validation.Valid @RequestBody TaskPublishDto body,
            HttpServletRequest request) {
        return R.success(service.publish(id, key, body, AuditContextDto.from(request)));
    }

    @Operation(summary = "启动任务")
    @PostMapping("/tasks/{id}/start")
    public R<TaskOperationReceiptVo> start(
            @PathVariable long id,
            @RequestHeader("Idempotency-Key") UUID key,
            @RequestBody TaskVersionDto body,
            HttpServletRequest request) {
        return R.success(service.start(id, key, body.version(), AuditContextDto.from(request)));
    }

    @Operation(summary = "停止任务")
    @PostMapping("/tasks/{id}/stop")
    public R<TaskOperationReceiptVo> stop(
            @PathVariable long id,
            @RequestHeader("Idempotency-Key") UUID key,
            @RequestBody TaskVersionDto body,
            HttpServletRequest request) {
        return R.success(service.stop(id, key, body.version(), AuditContextDto.from(request)));
    }

    @Operation(summary = "删除")
    @DeleteMapping("/tasks/{id}")
    public R<TaskOperationReceiptVo> delete(
            @PathVariable long id,
            @RequestHeader("Idempotency-Key") UUID key,
            @RequestHeader(name = HttpHeaders.IF_MATCH, required = false) String version,
            HttpServletRequest req) {
        return R.success(
                service.delete(id, key, VersionHeader.require(version), AuditContextDto.from(req)));
    }
}
