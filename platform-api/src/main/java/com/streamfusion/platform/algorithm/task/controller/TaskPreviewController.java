package com.streamfusion.platform.algorithm.task.controller;

import com.fasterxml.jackson.databind.JsonNode;
import com.streamfusion.platform.algorithm.task.service.impl.TaskLivePreview;
import com.streamfusion.platform.common.response.R;
import com.streamfusion.platform.common.security.ModuleAccess;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.*;

@RestController
@RequiredArgsConstructor
@RequestMapping("/algorithm/tasks/{taskId}/preview/{viewerId}")
@ModuleAccess("algorithm_task")
public class TaskPreviewController {
    private final TaskLivePreview preview;

    public record Offer(@NotBlank @Size(max = 32768) @Pattern(regexp = "(?s)^v=0.*") String sdp) {}

    @PostMapping
    public R<JsonNode> open(
            @PathVariable long taskId,
            @PathVariable UUID viewerId,
            @RequestBody @Valid Offer offer,
            HttpServletRequest request) {
        return relay(taskId, viewerId, request, offer.sdp());
    }

    @RequestMapping(method = {RequestMethod.PUT, RequestMethod.DELETE})
    public R<JsonNode> maintain(
            @PathVariable long taskId, @PathVariable UUID viewerId, HttpServletRequest request) {
        return relay(taskId, viewerId, request, null);
    }

    private R<JsonNode> relay(long taskId, UUID viewerId, HttpServletRequest request, String sdp) {
        var session = request.getSession(false);
        return R.success(
                preview.relay(
                        taskId,
                        viewerId,
                        session == null ? null : session.getId(),
                        request.getMethod(),
                        sdp));
    }
}
