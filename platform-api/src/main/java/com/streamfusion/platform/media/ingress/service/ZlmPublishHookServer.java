package com.streamfusion.platform.media.ingress.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.streamfusion.platform.media.ingress.config.IngressProperties;
import com.streamfusion.platform.media.ingress.strategy.IngressProtocolStrategy;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import org.springframework.stereotype.Component;

/** 本地回环 ZLM on_publish 回调监听服务，校验 Hook Token 并按协议策略执行推流鉴权。 */
@Component
public final class ZlmPublishHookServer implements AutoCloseable {
    private final IngressProperties config;
    private final ObjectMapper json;
    private final List<IngressProtocolStrategy> strategies;
    private final ThreadPoolExecutor hooks =
            new ThreadPoolExecutor(
                    1,
                    4,
                    30,
                    TimeUnit.SECONDS,
                    new ArrayBlockingQueue<>(16),
                    r -> {
                        var t = new Thread(r, "camera-ingress-hook");
                        t.setDaemon(true);
                        return t;
                    },
                    new ThreadPoolExecutor.AbortPolicy());
    private HttpServer server;

    public ZlmPublishHookServer(
            IngressProperties config, ObjectMapper json, List<IngressProtocolStrategy> strategies) {
        this.config = config;
        this.json = json;
        this.strategies = List.copyOf(strategies);
    }

    public void start(ScheduledThreadPoolExecutor maintenance) {
        try {
            server =
                    HttpServer.create(new InetSocketAddress("127.0.0.1", config.getHookPort()), 16);
            server.createContext("/publish/", exchange -> publish(exchange, maintenance));
            server.setExecutor(hooks);
            server.start();
        } catch (IOException failure) {
            throw new IllegalStateException("INGRESS_HOOK_BIND_FAILED");
        }
    }

    public boolean authorizedPublish(JsonNode value) {
        if (value == null
                || !value.isObject()
                || !"__defaultVhost__".equals(value.path("vhost").asText("__defaultVhost__")))
            return false;
        String appName = value.path("app").asText(),
                id = value.path("stream").asText(),
                ip = value.path("ip").asText();
        if (appName.startsWith("sf_preview_")
                && appName.matches("sf_preview_[a-f0-9]{12}")
                && id.matches("[a-f0-9]{32}(?:h264)?"))
            return Set.of("127.0.0.1", "::1").contains(ip);
        for (var strategy : strategies) {
            if (strategy.ownsApp(appName)) return strategy.authorizePublish(value);
        }
        return false;
    }

    private void publish(HttpExchange exchange, ScheduledThreadPoolExecutor maintenance)
            throws IOException {
        var timeout = maintenance.schedule(exchange::close, 2, TimeUnit.SECONDS);
        boolean allowed = false;
        try {
            if (!"POST".equals(exchange.getRequestMethod())
                    || !equal(
                            exchange.getRequestURI().getRawPath(),
                            "/publish/" + config.getHookToken()))
                throw new IllegalArgumentException();
            byte[] bytes = exchange.getRequestBody().readNBytes(16385);
            if (bytes.length > 16384) throw new IllegalArgumentException();
            allowed = authorizedPublish(json.readTree(bytes));
        } catch (IOException | RuntimeException failure) {
            /* deny closed; never log hook tokens or source params */
        } finally {
            timeout.cancel(false);
        }
        byte[] body =
                (allowed
                                ? "{\"code\":0,\"enable_rtsp\":true,\"enable_hls\":false,\"enable_mp4\":false}"
                                : "{\"code\":-1,\"msg\":\"PUBLISH_REJECTED\"}")
                        .getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().set("Content-Type", "application/json");
        exchange.sendResponseHeaders(200, body.length);
        try (var output = exchange.getResponseBody()) {
            output.write(body);
        } finally {
            exchange.close();
        }
    }

    private static boolean equal(String a, String b) {
        return a != null
                && b != null
                && MessageDigest.isEqual(
                        a.getBytes(StandardCharsets.UTF_8), b.getBytes(StandardCharsets.UTF_8));
    }

    @Override
    public void close() {
        if (server != null) server.stop(0);
        hooks.shutdownNow();
    }
}
