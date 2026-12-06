package com.streamfusion.platform.nodes;

import com.streamfusion.platform.common.exception.BusinessException;
import com.streamfusion.platform.common.exception.ErrorCode;
import com.streamfusion.platform.common.response.R;
import com.streamfusion.platform.common.web.ApiErrorWriter;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import java.security.Principal;
import java.time.LocalDateTime;
import java.util.Map;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/internal/algo/v1/nodes/capabilities")
@RequiredArgsConstructor
public class NodeReportingController {
    private final NodeCapabilityService reports;
    private final NodeRegistry registry;
    private final ApiErrorWriter errors;

    public record Snapshot(
            String connectionState,
            String reportStatus,
            LocalDateTime reportedAt,
            Map<String, String> scenarios,
            NodeCapability capability,
            NodeRecord.AssignmentCounts assignmentCounts) {}

    @GetMapping
    public R<Snapshot> current(Principal node, @RequestHeader("X-Agent-Instance") UUID instance) {
        var row = registry.get(node.getName());
        if (!instance.toString().equals(row.instanceId()))
            throw BusinessException.error(ErrorCode.CONFLICT);
        return R.success(
                new Snapshot(
                        row.connectionState(),
                        row.reportStatus(),
                        row.reportedAt(),
                        row.scenarios(),
                        row.capability(),
                        row.assignmentCounts()));
    }

    @PostMapping
    public R<Void> report(
            Principal node,
            @RequestHeader("X-Agent-Instance") UUID instance,
            @Valid @RequestBody NodeCapability report) {
        if (!reports.record(node.getName(), instance, report.sequence(), report))
            throw BusinessException.error(ErrorCode.CONFLICT);
        return R.success();
    }

    @ExceptionHandler({
        MethodArgumentNotValidException.class,
        HttpMessageNotReadableException.class
    })
    public ResponseEntity<Object> invalid(Exception error, HttpServletRequest request) {
        UUID instance;
        try {
            instance = UUID.fromString(request.getHeader("X-Agent-Instance"));
        } catch (IllegalArgumentException | NullPointerException invalidHeader) {
            return response(request, ErrorCode.VALIDATION_ERROR);
        }
        Long sequence =
                error instanceof MethodArgumentNotValidException invalid
                                && invalid.getBindingResult().getTarget()
                                        instanceof NodeCapability sample
                        ? sample.sequence()
                        : null;
        boolean current =
                reports.record(request.getUserPrincipal().getName(), instance, sequence, null);
        return response(request, current ? ErrorCode.VALIDATION_ERROR : ErrorCode.CONFLICT);
    }

    private ResponseEntity<Object> response(HttpServletRequest request, ErrorCode code) {
        return errors.entity(request, code.httpStatus(), code, null, new HttpHeaders());
    }
}
