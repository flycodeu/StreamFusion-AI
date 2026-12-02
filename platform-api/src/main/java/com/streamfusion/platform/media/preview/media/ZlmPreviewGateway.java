package com.streamfusion.platform.media.preview.media;

import static com.streamfusion.platform.media.preview.media.ZlmPreviewResponses.VHOST;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.streamfusion.platform.media.preview.PreviewDeadline;
import com.streamfusion.platform.media.preview.PreviewFailure;
import com.streamfusion.platform.media.preview.PreviewModels;
import com.streamfusion.platform.media.runtime.service.MediaRuntimeService.ActiveZlm;
import java.net.URI;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/** ZLM 本地/托管实例预览流媒体网关：管理拉流代理、WebRTC 握手、音频适配及转码协调。 */
@Component
public class ZlmPreviewGateway implements PreviewMediaGateway {
    private static final Logger LOG = LoggerFactory.getLogger(ZlmPreviewGateway.class);

    private final ZlmPreviewClient client;
    private final PreviewTranscodeRegistry registry;
    private final PreviewProcessInspector processes;
    private final HttpMediaRelay relay;
    private final ZlmTranscodeGateway transcodeGateway;
    private final java.util.concurrent.ConcurrentMap<String, Long> uncertainOpens =
            new java.util.concurrent.ConcurrentHashMap<>();

    public ZlmPreviewGateway(
            ObjectMapper json,
            com.streamfusion.platform.media.preview.execution.PreviewRuntimeProvider runtimes,
            PreviewTranscodeRegistry registry,
            PreviewProcessInspector processes) {
        this(json, runtimes, registry, processes, new HttpMediaRelay());
    }

    @org.springframework.beans.factory.annotation.Autowired
    public ZlmPreviewGateway(
            ObjectMapper json,
            com.streamfusion.platform.media.preview.execution.PreviewRuntimeProvider runtimes,
            PreviewTranscodeRegistry registry,
            PreviewProcessInspector processes,
            HttpMediaRelay relay) {
        this.client = new ZlmPreviewClient(json);
        this.registry = registry;
        this.processes = processes;
        this.relay = relay;
        this.transcodeGateway = new ZlmTranscodeGateway(this.client, runtimes, registry, processes);
        this.transcodeGateway.attachCloser(this::close);
    }

    @Override
    public Stream open(ActiveZlm runtime, String app, String id, URI source) {
        return open(runtime, app, id, source, PreviewDeadline.after(Duration.ofSeconds(18)));
    }

    @Override
    public Stream open(
            ActiveZlm runtime, String app, String id, URI source, PreviewDeadline deadline) {
        proxyConfig(runtime, deadline, false);
        return addProxy(runtime, app, id, source, deadline, false, true);
    }

    @Override
    public Stream openObservation(
            ActiveZlm runtime, String app, String id, URI source, PreviewDeadline deadline) {
        if (!app.matches("sf_preview_[a-f0-9]{12}") || !id.matches("[a-f0-9]{32}"))
            throw new PreviewFailure("CLEANUP_DESTINATION_REJECTED");
        proxyConfig(runtime, deadline, true);
        return addProxy(runtime, app, id, source, deadline, true, false);
    }

    @Override
    public Stream openViewer(Stream upstream, String app, String id, PreviewDeadline deadline) {
        return openOwnedExit(upstream, app, id, deadline, false);
    }

    @Override
    public Stream openTranscodeInput(
            Stream upstream, String app, String id, PreviewDeadline deadline) {
        return openOwnedExit(upstream, app, id, deadline, true);
    }

    @Override
    public boolean requiresAudioTranscode(Stream upstream, PreviewDeadline deadline) {
        if (!PreviewEncodingProfile.carriesAudio(
                transcodeGateway.encodingConfig(upstream, deadline).path("ffmpeg.cmd").asText()))
            return false;
        var params = tuple(upstream.app(), upstream.id());
        params.put("schema", "rtsp");
        return PreviewAudioTracks.requiresNormalization(
                client.call(upstream.runtime(), "getMediaList", params, deadline).path("data"));
    }

    private Stream openOwnedExit(
            Stream upstream,
            String app,
            String id,
            PreviewDeadline deadline,
            boolean encoderInput) {
        if (!upstream.app().equals(app)
                || !app.matches("sf_preview_[a-f0-9]{12}")
                || !upstream.id().matches("[a-f0-9]{32}(?:h264)?")
                || !upstream.proxyKey().equals(VHOST + "/" + app + "/" + upstream.id())
                || !id.matches("[a-f0-9]{32}")
                || upstream.id().equals(id))
            throw new PreviewFailure("CLEANUP_DESTINATION_REJECTED");
        String host = upstream.runtime().apiBase().getHost();
        if (!List.of("127.0.0.1", "localhost", "::1", "[::1]").contains(host))
            throw new PreviewFailure("CLEANUP_DESTINATION_REJECTED");
        var config = proxyConfig(upstream.runtime(), deadline, false);
        int port = config.path("rtsp.port").asInt(0);
        if (port < 1 || port > 65535) throw new PreviewFailure("ZLM_RTC_NOT_CONFIGURED");
        if (host.contains(":") && !host.startsWith("[")) host = "[" + host + "]";
        return addProxy(
                upstream.runtime(),
                app,
                id,
                URI.create("rtsp://" + host + ":" + port + "/" + app + "/" + upstream.id()),
                deadline,
                false,
                encoderInput || compatibleAudio(upstream, deadline));
    }

    private boolean compatibleAudio(Stream source, PreviewDeadline deadline) {
        var params = tuple(source.app(), source.id());
        params.put("schema", "rtsp");
        try {
            return PreviewAudioTracks.compatible(
                    client.call(
                                    source.runtime(),
                                    "getMediaList",
                                    params,
                                    deadline.within(Duration.ofSeconds(1)))
                            .path("data"));
        } catch (PreviewFailure unavailable) {
            deadline.check();
            return false;
        }
    }

    private JsonNode proxyConfig(ActiveZlm runtime, PreviewDeadline deadline, boolean observation) {
        JsonNode configs = client.call(runtime, "getServerConfig", Map.of(), deadline).path("data");
        if (!configs.isArray()
                || configs.isEmpty()
                || !"0".equals(configs.get(0).path("rtsp.directProxy").asText())
                || !observation
                        && configs.get(0).path("general.streamNoneReaderDelayMS").asLong(0) < 20000)
            throw new PreviewFailure("ZLM_RTC_NOT_CONFIGURED");
        return configs.get(0);
    }

    /** Dedicated-node preflight; reads configuration without pulling any camera. */
    public void checkNodeRuntime(
            ActiveZlm runtime,
            java.nio.file.Path ffmpeg,
            String mediaAddress,
            PreviewDeadline deadline) {
        var config = proxyConfig(runtime, deadline, false);
        if (!mediaAddress.equals(config.path("rtc.externIP").asText())
                || config.path("rtc.port").asInt() < 1
                || config.path("rtc.tcpPort").asInt() < 1
                || !"0".equals(config.path("api.apiDebug").asText())
                || !java.util.Set.of("127.0.0.1", "127.0.0.1,::1")
                        .contains(config.path("http.allow_ip_range").asText())
                || !ffmpeg.toAbsolutePath()
                        .normalize()
                        .toString()
                        .replace('\\', '/')
                        .equals(config.path("ffmpeg.bin").asText().replace('\\', '/')))
            throw new PreviewFailure("NODE_MEDIA_CONFIGURATION_INVALID");
    }

    private Stream addProxy(
            ActiveZlm runtime,
            String app,
            String id,
            URI source,
            PreviewDeadline deadline,
            boolean observation,
            boolean audio) {
        String identity = runtime.apiBase() + "/" + app + "/" + id;
        if (uncertainOpens.size() >= 256) throw new PreviewFailure("PREVIEW_BUSY");
        if (java.util.Set.of("http", "https").contains(source.getScheme())) {
            if (!java.util.Set.of("127.0.0.1", "localhost", "::1", "[::1]")
                    .contains(runtime.apiBase().getHost()))
                throw new PreviewFailure("HTTP_MEDIA_REQUIRES_LOCAL_NODE");
            source = relay.open(identity, source);
        }
        var params = tuple(app, id);
        params.put("url", source.toASCIIString());
        params.put("retry_count", "0");
        params.put("force", "0");
        params.put("timeout_sec", "8");
        if (observation) params.put("media_timeout_ms", "10000");
        params.put("rtp_type", "0");
        params.put("enable_rtsp", "1");
        params.put("enable_rtmp", "0");
        params.put("enable_hls", "0");
        params.put("enable_mp4", "0");
        params.put("enable_ts", "0");
        params.put("enable_fmp4", "0");
        params.put("enable_audio", audio ? "1" : "0");
        // The lease manager closes explicitly; this is also a crash-safety fallback.
        // Its verified grace period exceeds the whole 18s create budget, including local attach.
        params.put("auto_close", "1");
        uncertainOpens.put(identity, System.nanoTime() + TimeUnit.SECONDS.toNanos(30));
        JsonNode result;
        try {
            result = client.call(runtime, "addStreamProxy", params, deadline);
        } catch (PreviewFailure rejected) {
            // A definite ZLM rejection cannot publish a late proxy. Keep the fence only for
            // timeout/transport ambiguity, where a request may still complete after our call.
            if ("ZLM_REQUEST_FAILED".equals(rejected.reason())) uncertainOpens.remove(identity);
            String reason = relay.failure(identity);
            relay.close(identity);
            if (reason != null) throw new PreviewFailure(reason);
            throw rejected;
        }
        String key = result.path("data").path("key").asText();
        if (!key.equals(VHOST + "/" + app + "/" + id))
            throw new PreviewFailure("ZLM_INVALID_RESPONSE");
        uncertainOpens.remove(identity);
        return new Stream(runtime, app, id, key);
    }

    @Override
    public Transcode transcode(Stream source, String outputId) {
        return transcode(source, outputId, PreviewDeadline.after(Duration.ofSeconds(18)));
    }

    @Override
    public Transcode transcode(Stream source, String outputId, PreviewDeadline deadline) {
        return transcode(source, outputId, null, deadline);
    }

    @Override
    public String transcodeConfiguration(Stream source, PreviewDeadline deadline) {
        return transcodeGateway.encodingFingerprint(
                transcodeGateway.encodingConfig(source, deadline));
    }

    @Override
    public Transcode transcode(
            Stream source, String outputId, String configuration, PreviewDeadline deadline) {
        return transcodeGateway.transcode(source, outputId, configuration, deadline);
    }

    @Override
    public PreviewModels.Stats stats(Stream source, String outputId) {
        return stats(source, outputId, PreviewDeadline.after(Duration.ofSeconds(10)));
    }

    @Override
    public RawVideo observeRawVideo(Stream source, PreviewDeadline deadline) {
        var proxy =
                client.call(
                                source.runtime(),
                                "getProxyInfo",
                                Map.of("key", source.proxyKey()),
                                deadline)
                        .path("data");
        var media =
                client.call(
                                source.runtime(),
                                "getMediaList",
                                tuple(source.app(), source.id()),
                                deadline)
                        .path("data");
        return ZlmPreviewResponses.rawVideo(source, proxy, media);
    }

    @Override
    public PreviewModels.Stats stats(Stream source, String outputId, PreviewDeadline deadline) {
        String httpFailure =
                relay.failure(source.runtime().apiBase() + "/" + source.app() + "/" + source.id());
        if (httpFailure != null) throw new PreviewFailure(httpFailure);
        var params = tuple(source.app(), outputId);
        params.put("schema", "rtsp");
        var values = client.call(source.runtime(), "getMediaList", params, deadline).path("data");
        return ZlmPreviewResponses.stats(values);
    }

    @Override
    public PreviewModels.Answer answer(Stream source, String outputId, String sdp) {
        return answer(source, outputId, sdp, PreviewDeadline.after(Duration.ofSeconds(10)));
    }

    @Override
    public PreviewModels.Answer answer(
            Stream source, String outputId, String sdp, PreviewDeadline deadline) {
        var params = tuple(source.app(), outputId);
        params.put("type", "play");
        var result =
                client.request(
                        source.runtime(), "webrtc", params, sdp, "application/sdp", true, deadline);
        if (!result.path("sdp").isTextual() || !"answer".equals(result.path("type").asText()))
            throw new PreviewFailure("ZLM_INVALID_RESPONSE");
        return new PreviewModels.Answer(result.path("sdp").asText(), "answer");
    }

    @Override
    public void close(Stream source, Transcode output) {
        close(source, output, PreviewDeadline.after(Duration.ofSeconds(12)));
    }

    @Override
    public void closeRecovered(Stream source, PreviewDeadline deadline) {
        var outputs =
                registry.recoverable(source.runtime()).stream()
                        .filter(e -> e.app().equals(source.app()) && e.input().equals(source.id()))
                        .toList();
        if (outputs.isEmpty()) close(source, null, deadline);
        else
            for (var entry : outputs)
                close(source, new Transcode(entry.output(), entry.key()), deadline);
    }

    @Override
    public void close(Stream source, Transcode output, PreviewDeadline deadline) {
        if (!source.app().matches("sf_preview_[a-f0-9]{12}")
                || !source.id().matches("[a-f0-9]{32}")
                || !source.proxyKey().equals(VHOST + "/" + source.app() + "/" + source.id())
                || output != null
                        && (!output.id().equals(source.id() + "h264")
                                || !output.key().matches("[a-fA-F0-9]{32}")))
            throw new PreviewFailure("CLEANUP_DESTINATION_REJECTED");
        relay.close(source.runtime().apiBase() + "/" + source.app() + "/" + source.id());
        if (output != null) {
            registry.releasing(output.key());
            transcodeGateway.verifyTranscodeTarget(source, output, deadline);
        }
        RuntimeException failure = null;
        try {
            if (output != null)
                client.call(
                        source.runtime(), "delFFmpegSource", Map.of("key", output.key()), deadline);
        } catch (RuntimeException ex) {
            cleanupFailed("delFFmpegSource", source, ex);
            failure = ex;
        }
        try {
            client.call(
                    source.runtime(), "delStreamProxy", Map.of("key", source.proxyKey()), deadline);
        } catch (RuntimeException ex) {
            cleanupFailed("delStreamProxy", source, ex);
            if (failure == null) failure = ex;
        }
        requestStreamClose(source, source.id(), deadline);
        if (output != null) requestStreamClose(source, output.id(), deadline);
        if (failure != null) throw new PreviewFailure("CLEANUP_PENDING");
        String identity = source.runtime().apiBase() + "/" + source.app() + "/" + source.id();
        Long notBefore = uncertainOpens.get(identity);
        if (notBefore != null && System.nanoTime() - notBefore < 0)
            throw new PreviewFailure("CLEANUP_PENDING");
        try {
            if (hasMedia(source, source.id(), deadline)
                    || output != null && hasMedia(source, output.id(), deadline))
                throw new PreviewFailure("CLEANUP_PENDING");
        } catch (RuntimeException pending) {
            throw new PreviewFailure("CLEANUP_PENDING");
        }
        uncertainOpens.remove(identity);
        if (output != null) {
            if (!registry.canConfirmExit(output.key())) throw new PreviewFailure("CLEANUP_PENDING");
            try {
                if (transcodeGateway.ffmpegKeys(source.runtime(), deadline).contains(output.key())
                        || !processes.exited(
                                source.runtime(), source.app(), source.id(), output.id(), deadline))
                    throw new PreviewFailure("CLEANUP_PENDING");
                registry.exited(output.key());
            } catch (RuntimeException pending) {
                throw new PreviewFailure("CLEANUP_PENDING");
            }
        }
    }

    private void requestStreamClose(Stream source, String streamId, PreviewDeadline deadline) {
        var params = tuple(source.app(), streamId);
        params.put("force", "1");
        try {
            client.call(source.runtime(), "close_streams", params, deadline);
        } catch (RuntimeException ex) {
            // The producer may already have removed the stream. Verify media, job and process
            // state below before releasing the reservation.
            cleanupFailed("close_streams", source, ex);
        }
    }

    private static void cleanupFailed(String action, Stream source, RuntimeException failure) {
        LOG.warn(
                "Preview media cleanup pending action={} app={} streamId={} reasonCode={}",
                action,
                source.app(),
                source.id(),
                failure instanceof PreviewFailure known
                        ? known.reason()
                        : "DEPENDENCY_UNAVAILABLE");
    }

    @jakarta.annotation.PreDestroy
    public void closeRelay() {
        relay.close();
    }

    private boolean hasMedia(Stream source, String id, PreviewDeadline deadline) {
        JsonNode values =
                client.call(source.runtime(), "getMediaList", tuple(source.app(), id), deadline)
                        .path("data");
        if (values.isMissingNode() || values.isNull()) return false;
        if (!values.isArray()) throw new PreviewFailure("CLEANUP_PENDING");
        return !values.isEmpty();
    }

    @Override
    public boolean exists(Stream stream, PreviewDeadline deadline) {
        var params = tuple(stream.app(), stream.id());
        params.put("schema", "rtsp");
        // This deployed ZLM omits getMediaList.data for an empty result; rely on the explicit flag.
        var online =
                client.call(stream.runtime(), "isMediaOnline", params, deadline).path("online");
        if (!online.isBoolean()) throw new PreviewFailure("ZLM_INVALID_RESPONSE");
        return online.booleanValue();
    }

    private static LinkedHashMap<String, String> tuple(String app, String stream) {
        return new LinkedHashMap<>(Map.of("vhost", VHOST, "app", app, "stream", stream));
    }
}
