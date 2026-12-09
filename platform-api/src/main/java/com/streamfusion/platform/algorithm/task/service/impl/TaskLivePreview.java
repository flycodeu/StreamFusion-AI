package com.streamfusion.platform.algorithm.task.service.impl;

import com.fasterxml.jackson.databind.JsonNode;
import com.streamfusion.platform.algorithm.task.config.TaskPreviewNodes;
import com.streamfusion.platform.algorithm.task.mapper.TaskAssignmentMapper;
import com.streamfusion.platform.common.exception.BusinessException;
import com.streamfusion.platform.common.exception.ErrorCode;
import com.streamfusion.platform.common.util.PlatformTime;
import com.streamfusion.platform.media.preview.media.BoundedHttpBodies;
import java.io.IOException;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.time.Clock;
import java.time.Duration;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import lombok.RequiredArgsConstructor;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.stereotype.Service;

@Service
@RequiredArgsConstructor
@EnableConfigurationProperties(TaskPreviewNodes.class)
public class TaskLivePreview {
    private final TaskLookupService lookup;
    private final TaskAccess access;
    private final TaskAssignmentMapper assignments;
    private final TaskPreviewNodes nodes;
    private final TaskDocuments docs;
    private final Clock clock;
    private final HttpClient client =
            HttpClient.newBuilder()
                    .connectTimeout(Duration.ofSeconds(3))
                    .followRedirects(HttpClient.Redirect.NEVER)
                    .build();
    private static final Set<String> NODE_ERRORS =
            Set.of(
                    "PREVIEW_CAPACITY",
                    "PREVIEW_ENDED",
                    "PREVIEW_FORBIDDEN",
                    "PREVIEW_DISABLED",
                    "PREVIEW_RUN_NOT_ACTIVE",
                    "PREVIEW_STREAM_NOT_READY",
                    "RUN_NOT_FOUND",
                    "ZLM_WHEP_UNAVAILABLE",
                    "ZLM_NOT_CONFIGURED",
                    "ZLM_UNAVAILABLE",
                    "FFMPEG_NOT_FOUND");

    public JsonNode relay(long taskId, UUID viewerId, String sessionId, String method, String sdp) {
        if (sessionId == null) throw BusinessException.error(ErrorCode.UNAUTHORIZED);
        var task = lookup.row(taskId, access.actor(false), false);
        access.cameras().requireEnabledOwner(task.getCameraId());
        var run = assignments.previewRun(taskId, PlatformTime.nowMicros(clock));
        if (run == null) throw BusinessException.error(ErrorCode.TASK_PREVIEW_NOT_RUNNING);
        var mode = docs.readSnapshot(run.spec()).at("/runtime/preview/annotatedMode").asText();
        if (!"ALWAYS".equals(mode) && !"ON_DEMAND".equals(mode))
            throw BusinessException.error(ErrorCode.TASK_PREVIEW_DISABLED);
        var node = nodes.nodes().get(run.nodeId());
        if (node == null) throw BusinessException.error(ErrorCode.TASK_PREVIEW_NODE_NOT_CONFIGURED);
        var runId = UUID.fromString(run.runId());
        var viewer =
                TaskDocuments.digest(docs.encode(java.util.List.of(taskId, sessionId, viewerId)));
        String leasePath = "/internal/platform/v1/runs/" + runId + "/preview/" + viewer + "/";
        if (sdp == null) {
            exchange(node, leasePath, method, null, 8);
            return docs.json().createObjectNode();
        }
        try {
            var lease = exchange(node, leasePath, "POST", null, 6);
            var playback = lease == null ? "" : lease.path("playbackUrl").asText();
            // The node chooses a fresh endpoint. Keep its credentials scoped to this node
            // and to the opaque playback address issued for this viewer.
            if (!playback.matches(
                            "/internal/platform/v1/previews/" + viewer + "/[a-f0-9]{32}/whep/")
                    || !mode.equals(lease.path("mode").asText()))
                throw unavailable("TASK_PREVIEW_INVALID_ADDRESS");
            var answer = exchange(node, playback, "POST", sdp, 14);
            if (answer == null
                    || !"answer".equals(answer.path("type").asText())
                    || !answer.path("sdp").isTextual()
                    || !answer.path("sdp").asText().startsWith("v=0"))
                throw unavailable("TASK_PREVIEW_INVALID_ANSWER");
            return docs.json()
                    .createObjectNode()
                    .put("type", "answer")
                    .put("sdp", answer.path("sdp").asText());
        } catch (BusinessException ex) {
            try {
                exchange(node, leasePath, "DELETE", null, 3);
            } catch (BusinessException ignored) {
                // The agent expires any remaining viewer lease.
            }
            throw ex;
        }
    }

    private JsonNode exchange(
            TaskPreviewNodes.Node node,
            String path,
            String method,
            String sdp,
            int timeoutSeconds) {
        var body =
                sdp == null
                        ? HttpRequest.BodyPublishers.noBody()
                        : HttpRequest.BodyPublishers.ofString(docs.encode(Map.of("sdp", sdp)));
        var request =
                HttpRequest.newBuilder(node.baseUri().resolve(path))
                        .timeout(Duration.ofSeconds(timeoutSeconds))
                        .header("Authorization", "Bearer " + node.token())
                        .header("Content-Type", "application/json")
                        .method(method, body)
                        .build();
        var pending =
                client.sendAsync(
                        request,
                        BoundedHttpBodies.handler(
                                150_000, () -> unavailable("TASK_PREVIEW_NODE_UNAVAILABLE")));
        try {
            var response = pending.get(timeoutSeconds, TimeUnit.SECONDS);
            var value = docs.json().readTree(response.body());
            if (response.statusCode() != 200) {
                var reason = value == null ? "" : value.path("code").asText();
                throw unavailable(
                        NODE_ERRORS.contains(reason) ? reason : "TASK_PREVIEW_NODE_UNAVAILABLE");
            }
            return value;
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw unavailable("TASK_PREVIEW_NODE_UNAVAILABLE");
        } catch (IOException | ExecutionException | TimeoutException ex) {
            throw unavailable("TASK_PREVIEW_NODE_UNAVAILABLE");
        } finally {
            pending.cancel(true);
        }
    }

    private static BusinessException unavailable(String reason) {
        return BusinessException.error(ErrorCode.TASK_PREVIEW_NODE_UNAVAILABLE).diagnosed(reason);
    }
}
