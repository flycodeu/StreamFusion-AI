package com.streamfusion.platform.media.preview.media;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.streamfusion.platform.media.preview.PreviewDeadline;
import com.streamfusion.platform.media.preview.PreviewFailure;
import com.streamfusion.platform.media.runtime.service.MediaRuntimeService.ActiveZlm;
import java.io.ByteArrayOutputStream;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.Flow;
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
        var future = http.sendAsync(request, ignored -> new LimitedBody());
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
            if (value == null || !value.has("code") || value.path("code").asInt(-1) != 0) {
                LOG.warn(
                        "Preview media request rejected action={} responseCode={}",
                        api,
                        value == null ? -1 : value.path("code").asInt(-1));
                throw new PreviewFailure(signal ? "SIGNAL_REJECTED" : "ZLM_REQUEST_FAILED");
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

    private static String form(Map<String, String> params) {
        return params.entrySet().stream()
                .map(
                        e ->
                                URLEncoder.encode(e.getKey(), StandardCharsets.UTF_8)
                                        + "="
                                        + URLEncoder.encode(e.getValue(), StandardCharsets.UTF_8))
                .collect(java.util.stream.Collectors.joining("&"));
    }

    /** Cancels transfer before accumulating an unbounded response, including non-JSON bodies. */
    private static final class LimitedBody implements HttpResponse.BodySubscriber<byte[]> {
        private final CompletableFuture<byte[]> result = new CompletableFuture<>();
        private final ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        private Flow.Subscription subscription;

        @Override
        public CompletionStage<byte[]> getBody() {
            return result;
        }

        @Override
        public void onSubscribe(Flow.Subscription subscription) {
            this.subscription = subscription;
            subscription.request(1);
        }

        @Override
        public void onNext(List<ByteBuffer> buffers) {
            for (var buffer : buffers) {
                if (bytes.size() + buffer.remaining() > 1_048_576) {
                    subscription.cancel();
                    result.completeExceptionally(new PreviewFailure("ZLM_RESPONSE_TOO_LARGE"));
                    return;
                }
                byte[] chunk = new byte[buffer.remaining()];
                buffer.get(chunk);
                bytes.writeBytes(chunk);
            }
            subscription.request(1);
        }

        @Override
        public void onError(Throwable throwable) {
            result.completeExceptionally(throwable);
        }

        @Override
        public void onComplete() {
            result.complete(bytes.toByteArray());
        }
    }
}
