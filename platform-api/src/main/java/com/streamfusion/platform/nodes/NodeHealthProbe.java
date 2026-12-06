package com.streamfusion.platform.nodes;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.streamfusion.platform.common.util.PlatformTime;
import java.io.IOException;
import java.io.InputStream;
import java.net.ConnectException;
import java.net.URI;
import java.net.UnknownHostException;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import javax.net.ssl.SSLException;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

/** Probes an algorithm node's /health endpoint with bounded timeouts and response sizes. */
@Component
@RequiredArgsConstructor
public class NodeHealthProbe {
    private static final int MAX_BODY_BYTES = 8192;

    private final ObjectMapper json;
    private final Clock clock;
    private final HttpClient http =
            HttpClient.newBuilder()
                    .connectTimeout(Duration.ofSeconds(3))
                    .followRedirects(HttpClient.Redirect.NEVER)
                    .build();

    public NodeProbeResult probe(String protocol, String host, int port) {
        var probedAt = PlatformTime.nowMicros(clock);
        String authorityHost =
                host.contains(":") && !host.startsWith("[") ? "[" + host + "]" : host;
        URI target = URI.create(protocol + "://" + authorityHost + ":" + port + "/health");
        long started = System.nanoTime();
        try {
            HttpRequest request =
                    HttpRequest.newBuilder(target)
                            .timeout(Duration.ofSeconds(5))
                            .header("Accept", "application/json")
                            .GET()
                            .build();
            HttpResponse<InputStream> response =
                    http.send(request, HttpResponse.BodyHandlers.ofInputStream());
            long latencyMs = Math.max(1L, (System.nanoTime() - started) / 1_000_000L);
            byte[] body;
            try (InputStream stream = response.body()) {
                body = stream.readNBytes(MAX_BODY_BYTES + 1);
            }
            if (body.length > MAX_BODY_BYTES) {
                return new NodeProbeResult(
                        false, response.statusCode(), null, null, latencyMs, "节点健康响应体过大", probedAt);
            }
            if (response.statusCode() != 200) {
                return new NodeProbeResult(
                        false,
                        response.statusCode(),
                        null,
                        null,
                        latencyMs,
                        "节点返回 HTTP " + response.statusCode(),
                        probedAt);
            }
            JsonNode root = json.readTree(new String(body, StandardCharsets.UTF_8));
            String status = root.path("status").asText("");
            String service = root.path("service").asText("");
            String mode = root.path("mode").asText("");
            if (!"UP".equals(status) || !"node-agent".equals(service)) {
                return new NodeProbeResult(
                        false,
                        response.statusCode(),
                        service.isEmpty() ? null : service,
                        mode.isEmpty() ? null : mode,
                        latencyMs,
                        "目标服务不是有效的 node-agent（service="
                                + (service.isEmpty() ? "未知" : service)
                                + "）",
                        probedAt);
            }
            String modeLabel = "platform-sync".equals(mode) ? "平台同步" : "待同步";
            String summary = "连接正常（" + modeLabel + "，" + latencyMs + " ms）";
            return new NodeProbeResult(
                    true,
                    response.statusCode(),
                    service,
                    mode.isEmpty() ? null : mode,
                    latencyMs,
                    summary,
                    probedAt);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            long latencyMs = Math.max(1L, (System.nanoTime() - started) / 1_000_000L);
            return new NodeProbeResult(false, null, null, null, latencyMs, "探测被中断", probedAt);
        } catch (Exception e) {
            long latencyMs = Math.max(1L, (System.nanoTime() - started) / 1_000_000L);
            return new NodeProbeResult(
                    false, null, null, null, latencyMs, classifyFailure(e), probedAt);
        }
    }

    private static String classifyFailure(Throwable ex) {
        Throwable cursor = ex;
        while (cursor != null) {
            if (cursor instanceof HttpTimeoutException) {
                return "连接或响应超时，请确认节点地址可达且端口未被防火墙拦截";
            }
            if (cursor instanceof ConnectException) {
                return "连接被拒绝，请确认节点服务已启动且端口正确";
            }
            if (cursor instanceof UnknownHostException) {
                return "无法解析节点主机地址";
            }
            if (cursor instanceof SSLException) {
                return "TLS 握手或证书校验失败";
            }
            if (cursor instanceof IOException
                    && cursor.getMessage() != null
                    && cursor.getMessage().contains("GOAWAY")) {
                return "节点连接被提前关闭";
            }
            cursor = cursor.getCause();
        }
        return "节点不可达，请核对协议、主机地址与端口";
    }
}
