package com.streamfusion.platform.algorithm.task.controller;

import com.streamfusion.platform.algorithm.task.pojo.dto.NodeDetectionDto;
import com.streamfusion.platform.algorithm.task.pojo.dto.NodeReceiptDto;
import com.streamfusion.platform.algorithm.task.pojo.dto.NodeRegistrationDto;
import com.streamfusion.platform.algorithm.task.pojo.dto.NodeSourceHealthDto;
import com.streamfusion.platform.algorithm.task.pojo.dto.NodeSyncDto;
import com.streamfusion.platform.algorithm.task.pojo.vo.NodeInventoryVo;
import com.streamfusion.platform.algorithm.task.pojo.vo.NodeReceiptVo;
import com.streamfusion.platform.algorithm.task.pojo.vo.NodeStreamVo;
import com.streamfusion.platform.algorithm.task.pojo.vo.NodeWatchVo;
import com.streamfusion.platform.algorithm.task.pojo.vo.ObservationGrantVo;
import com.streamfusion.platform.algorithm.task.service.AlgorithmNodeService;
import com.streamfusion.platform.common.response.R;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.PositiveOrZero;
import java.security.Principal;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.http.CacheControl;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.context.request.async.DeferredResult;

@Tag(name = "算法节点接入")
@RestController
@RequestMapping("/internal/algo/v1")
@RequiredArgsConstructor
public class AlgorithmNodeController {
    private final AlgorithmNodeService service;

    @Operation(summary = "注册节点实例")
    @PostMapping("/nodes/register")
    public R<Map<String, Object>> register(
            Principal node, @Valid @RequestBody NodeRegistrationDto request) {
        service.register(node.getName(), request);
        return R.success(
                Map.of("resultProtocolVersions", List.of("2.0"), "resultEvidenceRecovery", true));
    }

    @Operation(summary = "节点实例优雅下线")
    @PostMapping("/nodes/offline")
    public R<Void> offline(Principal node, @RequestHeader("X-Agent-Instance") UUID instance) {
        service.offline(node.getName(), instance);
        return R.success();
    }

    @Operation(summary = "对账并拉取分配清单")
    @PostMapping("/nodes/sync")
    public NodeInventoryVo sync(Principal node, @Valid @RequestBody NodeSyncDto request) {
        return service.sync(node.getName(), request);
    }

    @Operation(summary = "等待分配变更")
    @GetMapping("/nodes/watch")
    public DeferredResult<R<NodeWatchVo>> watch(
            Principal node,
            @RequestHeader("X-Agent-Instance") UUID instance,
            @RequestParam @PositiveOrZero long sinceRevision,
            @RequestParam(defaultValue = "25") @Min(0) @Max(25) int seconds) {
        return service.watch(node.getName(), instance, sinceRevision, seconds);
    }

    @Operation(summary = "获取不可变任务快照")
    @GetMapping("/assignments/{id}/versions/{version}/spec")
    public ResponseEntity<byte[]> spec(
            Principal node,
            @RequestHeader("X-Agent-Instance") UUID instance,
            @PathVariable long id,
            @PathVariable long version) {
        var snapshot = service.snapshot(node.getName(), instance, id, version);
        return ResponseEntity.ok()
                .contentType(MediaType.APPLICATION_JSON)
                .cacheControl(CacheControl.noStore())
                .eTag(snapshot.sha256())
                .body(snapshot.content().getBytes(java.nio.charset.StandardCharsets.UTF_8));
    }

    @Operation(summary = "获取有限观察窗口")
    @GetMapping("/assignments/{id}/versions/{version}/windows")
    public R<ObservationGrantVo> windows(
            Principal node,
            @RequestHeader("X-Agent-Instance") UUID instance,
            @PathVariable long id,
            @PathVariable long version) {
        var snapshot = service.snapshot(node.getName(), instance, id, version);
        return R.success(new ObservationGrantVo(snapshot.validUntil(), snapshot.windows()));
    }

    @Operation(summary = "兑换当前任务码流地址")
    @PostMapping("/assignments/{id}/versions/{version}/stream")
    public ResponseEntity<R<NodeStreamVo>> stream(
            Principal node,
            @RequestHeader("X-Agent-Instance") UUID instance,
            @PathVariable long id,
            @PathVariable long version) {
        return ResponseEntity.ok()
                .cacheControl(CacheControl.noStore())
                .body(R.success(service.stream(node.getName(), instance, id, version)));
    }

    @Operation(summary = "提交节点回执")
    @PostMapping("/assignments/{id}/versions/{version}/receipts")
    public R<NodeReceiptVo> report(
            Principal node,
            @RequestHeader("X-Agent-Instance") UUID instance,
            @PathVariable long id,
            @PathVariable long version,
            @Valid @RequestBody NodeReceiptDto report) {
        return R.success(service.report(node.getName(), instance, id, version, report));
    }

    @Operation(summary = "批量上报视频源健康快照，返回已接收的运行 ID")
    @PostMapping("/nodes/source-health")
    public R<List<String>> sourceHealth(
            Principal node,
            @RequestHeader("X-Agent-Instance") UUID instance,
            @Valid @RequestBody NodeSourceHealthDto request) {
        return R.success(service.sourceHealth(node.getName(), instance, request));
    }

    @Operation(summary = "上报检测结果")
    @PostMapping("/events")
    public R<Void> event(
            Principal node,
            @RequestHeader("X-Agent-Instance") UUID instance,
            @Valid @RequestBody NodeDetectionDto event) {
        service.event(node.getName(), instance, event);
        return R.success();
    }
}
