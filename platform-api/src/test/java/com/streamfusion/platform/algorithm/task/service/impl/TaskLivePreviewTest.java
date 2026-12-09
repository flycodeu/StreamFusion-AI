package com.streamfusion.platform.algorithm.task.service.impl;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.streamfusion.platform.algorithm.task.config.TaskPreviewNodes;
import com.streamfusion.platform.algorithm.task.mapper.TaskAssignmentMapper;
import com.streamfusion.platform.algorithm.task.pojo.entity.AlgorithmTaskEntity;
import com.streamfusion.platform.camera.scope.CameraAccessService;
import com.streamfusion.platform.common.exception.BusinessException;
import com.sun.net.httpserver.HttpServer;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;

class TaskLivePreviewTest {
    @Test
    void targetsCurrentRunAndIsolatesViewersByHttpSession() throws Exception {
        var calls = new CopyOnWriteArrayList<String>();
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        var token = "preview-key-" + "x".repeat(32);
        var issued = new AtomicReference<String>();
        var foreign = new AtomicBoolean();
        server.createContext(
                "/internal/platform/v1/",
                exchange -> {
                    try (exchange) {
                        if (!("Bearer " + token)
                                .equals(exchange.getRequestHeaders().getFirst("Authorization"))) {
                            exchange.sendResponseHeaders(403, -1);
                            return;
                        }
                        calls.add(
                                exchange.getRequestMethod()
                                        + " "
                                        + exchange.getRequestURI().getPath());
                        String response =
                                "{\"type\":\"answer\",\"sdp\":\"v=0\\r\\n\",\"unused\":true}";
                        String requestPath = exchange.getRequestURI().getPath();
                        if (requestPath.startsWith("/internal/platform/v1/runs/")
                                && "POST".equals(exchange.getRequestMethod())) {
                            String[] segments = requestPath.split("/");
                            issued.set(
                                    "/internal/platform/v1/previews/"
                                            + segments[segments.length - 1]
                                            + "/"
                                            + UUID.randomUUID().toString().replace("-", "")
                                            + "/whep/");
                            response =
                                    "{\"mode\":\"ON_DEMAND\",\"playbackUrl\":\""
                                            + (foreign.get() ? "https://example.invalid" : "")
                                            + issued.get()
                                            + "\"}";
                        }
                        var body = response.getBytes(StandardCharsets.UTF_8);
                        exchange.sendResponseHeaders(200, body.length);
                        exchange.getResponseBody().write(body);
                    }
                });
        server.start();
        try {
            var access = mock(TaskAccess.class);
            var actor = new CameraAccessService.Actor(42L, false);
            when(access.actor(false)).thenReturn(actor);
            when(access.cameras()).thenReturn(mock(CameraAccessService.class));
            var tasks = mock(TaskLookupService.class);
            var task = new AlgorithmTaskEntity();
            task.setCameraId(10L);
            when(tasks.row(7L, actor, false)).thenReturn(task);
            var assignments = mock(TaskAssignmentMapper.class);
            var run = UUID.randomUUID();
            when(assignments.previewRun(eq(7L), any()))
                    .thenReturn(
                            new TaskAssignmentMapper.PreviewRun(
                                    "test-edge",
                                    run.toString(),
                                    "{\"runtime\":{\"preview\":{\"annotatedMode\":\"ON_DEMAND\"}}}"));
            var nodes =
                    new TaskPreviewNodes(
                            Map.of(
                                    "test-edge",
                                    new TaskPreviewNodes.Node(
                                            URI.create(
                                                    "http://127.0.0.1:"
                                                            + server.getAddress().getPort()),
                                            token)));
            var service =
                    new TaskLivePreview(
                            tasks,
                            access,
                            assignments,
                            nodes,
                            new TaskDocuments(new ObjectMapper()),
                            Clock.systemUTC());
            var viewer = UUID.randomUUID();
            var answer = service.relay(7L, viewer, "session-a", "POST", "v=0\r\n");
            assertThat(answer.path("sdp").asText()).isEqualTo("v=0\r\n");
            assertThat(answer.has("unused")).isFalse();
            service.relay(7L, viewer, "session-a", "PUT", null);
            service.relay(7L, viewer, "session-b", "DELETE", null);
            assertThat(calls.get(0))
                    .startsWith("POST /internal/platform/v1/runs/" + run + "/preview/");
            assertThat(calls.get(1)).isEqualTo("POST " + issued.get());
            assertThat(calls.get(2)).isEqualTo(calls.get(0).replaceFirst("POST", "PUT"));
            assertThat(calls.get(3)).isNotEqualTo(calls.get(0).replaceFirst("POST", "DELETE"));
            foreign.set(true);
            assertThatThrownBy(() -> service.relay(7L, viewer, "session-a", "POST", "v=0"))
                    .isInstanceOf(BusinessException.class);
            assertThat(calls.get(4)).isEqualTo(calls.get(0));
            assertThat(calls.get(5)).isEqualTo(calls.get(0).replaceFirst("POST", "DELETE"));
            when(assignments.previewRun(eq(7L), any())).thenReturn(null);
            assertThatThrownBy(() -> service.relay(7L, viewer, "session-a", "PUT", null))
                    .isInstanceOf(BusinessException.class);
            assertThat(calls).hasSize(6);
        } finally {
            server.stop(0);
        }
    }
}
