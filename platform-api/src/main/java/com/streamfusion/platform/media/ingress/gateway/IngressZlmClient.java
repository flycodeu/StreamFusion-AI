package com.streamfusion.platform.media.ingress.gateway;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.streamfusion.platform.media.ingress.gb28181.GbRtpJournal;
import com.streamfusion.platform.media.preview.PreviewDeadline;
import com.streamfusion.platform.media.preview.PreviewFailure;
import com.streamfusion.platform.media.preview.media.BoundedHttpBodies;
import com.streamfusion.platform.media.runtime.service.MediaRuntimeService.ActiveZlm;
import java.net.*;
import java.net.http.*;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.*;
import org.springframework.stereotype.Component;

/** Only the deployment-selected loopback ZLM; callers cannot supply an API endpoint or key. */
@Component
public final class IngressZlmClient {
    private final ObjectMapper json;
    private final HttpClient http =
            HttpClient.newBuilder()
                    .connectTimeout(Duration.ofSeconds(2))
                    .followRedirects(HttpClient.Redirect.NEVER)
                    .build();

    public IngressZlmClient(ObjectMapper json) {
        this.json = json;
    }

    public JsonNode call(
            ActiveZlm runtime, String api, Map<String, String> values, PreviewDeadline deadline) {
        if (!Set.of("127.0.0.1", "localhost", "::1", "[::1]").contains(runtime.apiBase().getHost()))
            throw new PreviewFailure("INGRESS_REQUIRES_LOCAL_ZLM");
        var params = new LinkedHashMap<>(values);
        params.put("secret", runtime.secret());
        String form = BoundedHttpBodies.formEncode(params);
        var request =
                HttpRequest.newBuilder(runtime.apiBase().resolve("/index/api/" + api))
                        .timeout(
                                deadline.remaining().compareTo(Duration.ofSeconds(3)) < 0
                                        ? deadline.remaining()
                                        : Duration.ofSeconds(3))
                        .header("Content-Type", "application/x-www-form-urlencoded")
                        .POST(HttpRequest.BodyPublishers.ofString(form))
                        .build();
        var future =
                http.sendAsync(
                        request,
                        BoundedHttpBodies.handler(
                                1_048_576, () -> new PreviewFailure("INGRESS_ZLM_UNAVAILABLE")));
        try {
            var response =
                    future.get(
                            Math.min(deadline.remaining().toNanos(), TimeUnit.SECONDS.toNanos(3)),
                            TimeUnit.NANOSECONDS);
            if (response.statusCode() != 200) throw new PreviewFailure("INGRESS_ZLM_UNAVAILABLE");
            var result = json.readTree(response.body());
            if (result == null || result.path("code").asInt(-1) != 0)
                throw new PreviewFailure("INGRESS_ZLM_REJECTED");
            return result;
        } catch (InterruptedException failure) {
            Thread.currentThread().interrupt();
            throw new PreviewFailure("CANCELLED");
        } catch (ExecutionException | TimeoutException | java.io.IOException failure) {
            throw new PreviewFailure("INGRESS_ZLM_UNAVAILABLE");
        } finally {
            future.cancel(true);
        }
    }

    public JsonNode configuration(ActiveZlm runtime, PreviewDeadline deadline) {
        var data = call(runtime, "getServerConfig", Map.of(), deadline).path("data");
        if (!data.isArray() || data.isEmpty()) throw new PreviewFailure("INGRESS_ZLM_UNAVAILABLE");
        return data.get(0);
    }

    public void close(ActiveZlm runtime, GbRtpJournal.Entry entry, PreviewDeadline deadline) {
        if (!entry.valid() || !entry.matches(runtime))
            throw new PreviewFailure("GB_RECOVERY_REQUIRED");
        var tuple =
                Map.of("vhost", "__defaultVhost__", "app", entry.app(), "stream_id", entry.id());
        call(runtime, "closeRtpServer", tuple, deadline);
        call(
                runtime,
                "close_streams",
                Map.of(
                        "vhost",
                        "__defaultVhost__",
                        "app",
                        entry.app(),
                        "stream",
                        entry.id(),
                        "force",
                        "1"),
                deadline);
        var receivers = call(runtime, "listRtpServer", Map.of(), deadline).path("data");
        if (!receivers.isArray() && !receivers.isNull() && !receivers.isMissingNode())
            throw new PreviewFailure("GB_RECOVERY_REQUIRED");
        if (receivers.isArray())
            for (var receiver : receivers)
                if (entry.id().equals(receiver.path("stream_id").asText()))
                    throw new PreviewFailure("GB_RECOVERY_REQUIRED");
    }
}
