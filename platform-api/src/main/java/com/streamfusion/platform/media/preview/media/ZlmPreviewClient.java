package com.streamfusion.platform.media.preview.media;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.streamfusion.platform.media.preview.PreviewDeadline;
import com.streamfusion.platform.media.preview.PreviewFailure;
import com.streamfusion.platform.media.runtime.service.MediaRuntimeService.ActiveZlm;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** ZLM control and SDP transport, shared by Platform and Preview Node. */
final class ZlmPreviewClient {
    private static final Logger LOG = LoggerFactory.getLogger(ZlmPreviewClient.class);
    private final HttpClient http =
            HttpClient.newBuilder()
                    .connectTimeout(Duration.ofSeconds(3))
                    .followRedirects(HttpClient.Redirect.NEVER)
                    .build();
    private final ObjectMapper json;

    ZlmPreviewClient(ObjectMapper json) {
        this.json = json;
    }

    JsonNode call(
            ActiveZlm runtime, String api, Map<String, String> values, PreviewDeadline deadline) {
        var params = new LinkedHashMap<>(values);
        params.put("secret", runtime.secret());
        return request(
                runtime,
                api,
                Map.of(),
                form(params),
                "application/x-www-form-urlencoded",
                false,
                deadline);
    }

    JsonNode request(
            ActiveZlm runtime,
            String api,
            Map<String, String> query,
            String body,
            String contentType,
            boolean signal,
            PreviewDeadline deadline) {
        URI endpoint =
                runtime.apiBase()
                        .resolve("/index/api/" + api + (query.isEmpty() ? "" : "?" + form(query)));
        Duration remaining = deadline.remaining();
        Duration timeout =
                remaining.compareTo(Duration.ofSeconds(12)) < 0
                        ? remaining
                        : Duration.ofSeconds(12);
        HttpRequest request =
                HttpRequest.newBuilder(endpoint)
                        .timeout(timeout)
                        .header("Content-Type", contentType)
                        .POST(HttpRequest.BodyPublishers.ofString(body, StandardCharsets.UTF_8))
                        .build();
        var future =
                http.sendAsync(
                        request,
                        BoundedHttpBodies.handler(
                                1_048_576, () -> new PreviewFailure("ZLM_RESPONSE_TOO_LARGE")));
        try {
            HttpResponse<byte[]> response;
            while (true) {
                long slice =
                        Math.min(
                                TimeUnit.MILLISECONDS.toNanos(100), deadline.remaining().toNanos());
                try {
                    response = future.get(slice, TimeUnit.NANOSECONDS);
                    break;
                } catch (java.util.concurrent.TimeoutException waiting) {
                    deadline.check();
                }
            }
            if (response.statusCode() != 200) throw new PreviewFailure("ZLM_UNAVAILABLE");
            JsonNode value = json.readTree(response.body());
            if (value == null
                    || !value.path("code").isIntegralNumber()
                    || !value.path("code").canConvertToInt())
                throw new PreviewFailure("ZLM_INVALID_RESPONSE");
            if (value.path("code").intValue() != 0) {
                String reason = rejectionReason(api, value.path("msg").asText().trim(), signal);
                LOG.warn(
                        "Preview media request rejected action={} responseCode={} reasonCode={}",
                        api,
                        value.path("code").intValue(),
                        reason);
                throw new PreviewFailure(reason);
            }
            return value;
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new PreviewFailure("CANCELLED");
        } catch (java.util.concurrent.ExecutionException | java.io.IOException ex) {
            deadline.check();
            if (ex instanceof java.net.http.HttpTimeoutException
                    || ex.getCause() instanceof java.net.http.HttpTimeoutException)
                throw new PreviewFailure("PREVIEW_TIMEOUT");
            throw new PreviewFailure("ZLM_UNAVAILABLE");
        } finally {
            future.cancel(true);
        }
    }

    private static String rejectionReason(String api, String message, boolean signal) {
        if ("addStreamProxy".equals(api)) {
            if (message.equalsIgnoreCase("Unknown system error -10061")
                    || message.equalsIgnoreCase("Connection refused"))
                return "SOURCE_CONNECTION_REFUSED";
            if (message.matches(
                    "(?i)(?:(?:OPTIONS|DESCRIBE|SETUP|PLAY)\\s*:\\s*)?401\\s+Unauthorized"))
                return "STREAM_URI_AUTH_REJECTED";
        }
        return signal ? "SIGNAL_REJECTED" : "ZLM_REQUEST_FAILED";
    }

    private static String form(Map<String, String> params) {
        return BoundedHttpBodies.formEncode(params);
    }
}
