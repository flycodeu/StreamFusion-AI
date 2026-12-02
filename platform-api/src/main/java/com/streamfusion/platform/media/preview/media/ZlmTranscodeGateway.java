package com.streamfusion.platform.media.preview.media;

import static com.streamfusion.platform.media.preview.media.ZlmPreviewResponses.VHOST;

import com.fasterxml.jackson.databind.JsonNode;
import com.streamfusion.platform.media.preview.PreviewDeadline;
import com.streamfusion.platform.media.preview.PreviewFailure;
import com.streamfusion.platform.media.preview.execution.PreviewRuntimeProvider;
import com.streamfusion.platform.media.preview.media.PreviewMediaGateway.Stream;
import com.streamfusion.platform.media.preview.media.PreviewMediaGateway.Transcode;
import com.streamfusion.platform.media.runtime.service.MediaRuntimeService.ActiveZlm;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.HashSet;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/** ZLM FFmpeg 转码生命周期网关：负责转码参数校验、指纹计算、恢复清理及退出确认。 */
final class ZlmTranscodeGateway {
    private static final Duration MIN_START_REMAINING = Duration.ofSeconds(10);
    private static final Duration RECOVERY_BUDGET = Duration.ofMillis(500);

    private final ZlmPreviewClient client;
    private final PreviewRuntimeProvider runtimes;
    private final PreviewTranscodeRegistry registry;
    private final PreviewProcessInspector processes;

    ZlmTranscodeGateway(
            ZlmPreviewClient client,
            PreviewRuntimeProvider runtimes,
            PreviewTranscodeRegistry registry,
            PreviewProcessInspector processes) {
        this.client = client;
        this.runtimes = runtimes;
        this.registry = registry;
        this.processes = processes;
    }

    JsonNode encodingConfig(Stream source, PreviewDeadline deadline) {
        JsonNode configs =
                client.call(source.runtime(), "getServerConfig", Map.of(), deadline).path("data");
        if (!configs.isArray() || configs.isEmpty())
            throw new PreviewFailure("TRANSCODE_NOT_CONFIGURED");
        return configs.get(0);
    }

    String encodingFingerprint(JsonNode config) {
        try {
            String value =
                    config.path("ffmpeg.bin").asText()
                            + "\n"
                            + config.path("ffmpeg.cmd").asText()
                            + "\n"
                            + config.path("rtsp.port").asText()
                            + "\n"
                            + config.path("rtmp.port").asText()
                            + "\n"
                            + runtimes.activeFfmpeg().map(Object::toString).orElse("");
            return java.util.HexFormat.of()
                    .formatHex(
                            java.security.MessageDigest.getInstance("SHA-256")
                                    .digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (java.security.NoSuchAlgorithmException ex) {
            throw new IllegalStateException("SHA-256 unavailable", ex);
        }
    }

    Transcode transcode(
            Stream source, String outputId, String configuration, PreviewDeadline deadline) {
        if (!source.app().matches("sf_preview_[a-f0-9]{12}")
                || !source.id().matches("[a-f0-9]{32}")
                || !(source.id() + "h264").equals(outputId))
            throw new PreviewFailure("TRANSCODE_NOT_CONFIGURED");
        JsonNode config = encodingConfig(source, deadline);
        if (configuration != null && !configuration.equals(encodingFingerprint(config)))
            throw new PreviewFailure("CONFIGURATION_CHANGED");
        String command = config.path("ffmpeg.cmd").asText();
        String binary = config.path("ffmpeg.bin").asText();
        var selected = runtimes.activeFfmpeg();
        if (selected.isEmpty()
                || binary.isBlank()
                || !command.startsWith("%s ")
                || binary.chars().anyMatch(Character::isWhitespace)
                || !command.matches(
                        "(?s).*-(?:c:v|vcodec)\\s+(?:libx264|h264_nvenc|h264_qsv|h264_amf)(?:\\s.*|$)"))
            throw new PreviewFailure("TRANSCODE_NOT_CONFIGURED");
        try {
            Path configured = Path.of(binary);
            if (!configured.isAbsolute())
                configured = source.runtime().executablePath().getParent().resolve(configured);
            if (!Files.isSameFile(configured, selected.get().executablePath()))
                throw new PreviewFailure("TRANSCODE_VERSION_MISMATCH");
        } catch (java.io.IOException | java.nio.file.InvalidPathException ex) {
            throw new PreviewFailure("TRANSCODE_NOT_CONFIGURED");
        }
        boolean audio = PreviewEncodingProfile.carriesAudio(command);
        int rtsp = config.path("rtsp.port").asInt(0), rtmp = config.path("rtmp.port").asInt(0);
        if (rtsp < 1 || rtsp > 65535 || !audio && (rtmp < 1 || rtmp > 65535))
            throw new PreviewFailure("TRANSCODE_NOT_CONFIGURED");
        String host = source.runtime().apiBase().getHost();
        if (host.contains(":") && !host.startsWith("[")) host = "[" + host + "]";
        // FFmpeg only receives a local random stream URL; upstream credentials never enter its
        // command.
        String destination =
                (audio ? "rtsp://" : "rtmp://")
                        + host
                        + ":"
                        + (audio ? rtsp : rtmp)
                        + "/"
                        + source.app()
                        + "/"
                        + outputId;
        Transcode reference;
        try {
            reference =
                    new Transcode(
                            outputId,
                            java.util.HexFormat.of()
                                    .formatHex(
                                            java.security.MessageDigest.getInstance("MD5")
                                                    .digest(
                                                            destination.getBytes(
                                                                    StandardCharsets.UTF_8))));
        } catch (java.security.NoSuchAlgorithmException ex) {
            throw new IllegalStateException("MD5 unavailable");
        }
        recover(source.runtime(), deadline);
        if (!processes.exited(source.runtime(), source.app(), source.id(), outputId, deadline))
            throw new PreviewFailure("TRANSCODE_RECOVERY_REQUIRED");
        registry.register(source, reference);
        try {
            var result =
                    client.call(
                            source.runtime(),
                            "addFFmpegSource",
                            Map.of(
                                    "src_url",
                                    "rtsp://"
                                            + host
                                            + ":"
                                            + rtsp
                                            + "/"
                                            + source.app()
                                            + "/"
                                            + source.id(),
                                    "dst_url",
                                    destination,
                                    "timeout_ms",
                                    "8000",
                                    "enable_hls",
                                    "0",
                                    "enable_mp4",
                                    "0"),
                            deadline);
            String key = result.path("data").path("key").asText();
            if (!key.equalsIgnoreCase(reference.key()))
                throw new PreviewFailure("ZLM_INVALID_RESPONSE");
            registry.started(reference.key());
            return reference;
        } catch (PreviewFailure failure) {
            throw new PreviewFailure(failure.reason(), reference);
        }
    }

    void verifyTranscodeTarget(Stream source, Transcode output, PreviewDeadline deadline) {
        JsonNode jobs =
                client.call(source.runtime(), "listFFmpegSource", Map.of(), deadline).path("data");
        if (jobs.isNull() || jobs.isMissingNode()) return;
        if (!jobs.isArray()) throw new PreviewFailure("CLEANUP_PENDING");
        for (JsonNode job : jobs) {
            if (!output.key().equalsIgnoreCase(job.path("key").asText())) continue;
            if (!(localTuple(job.path("dst_url").asText(), "rtmp", source.app(), output.id())
                            || localTuple(
                                    job.path("dst_url").asText(),
                                    "rtsp",
                                    source.app(),
                                    output.id()))
                    || !localTuple(job.path("src_url").asText(), "rtsp", source.app(), source.id()))
                throw new PreviewFailure("CLEANUP_DESTINATION_REJECTED");
        }
    }

    Set<String> ffmpegKeys(ActiveZlm runtime, PreviewDeadline deadline) {
        var result = client.call(runtime, "listFFmpegSource", Map.of(), deadline);
        JsonNode values = result.path("data");
        if (values.isMissingNode() || values.isNull()) return new HashSet<>();
        if (!values.isArray()) throw new PreviewFailure("TRANSCODE_RECOVERY_REQUIRED");
        var keys = new HashSet<String>();
        for (JsonNode value : values) {
            String key = value.path("key").asText();
            if (!key.matches("[a-fA-F0-9]{32}"))
                throw new PreviewFailure("TRANSCODE_RECOVERY_REQUIRED");
            keys.add(key.toLowerCase(Locale.ROOT));
        }
        return keys;
    }

    private void recover(ActiveZlm runtime, PreviewDeadline deadline) {
        Duration available = deadline.remaining().minus(MIN_START_REMAINING);
        if (available.isNegative() || available.isZero()) return;
        var pending = registry.nextRecoverable(runtime);
        if (pending.isEmpty()) return;
        var entry = pending.get();
        var stream =
                new Stream(
                        runtime,
                        entry.app(),
                        entry.input(),
                        VHOST + "/" + entry.app() + "/" + entry.input());
        try {
            closeHandler.close(
                    stream,
                    new Transcode(entry.output(), entry.key()),
                    deadline.within(
                            available.compareTo(RECOVERY_BUDGET) < 0
                                    ? available
                                    : RECOVERY_BUDGET));
        } catch (PreviewFailure stillPending) {
            deadline.check();
        }
    }

    @FunctionalInterface
    interface CloseHandler {
        void close(Stream source, Transcode output, PreviewDeadline deadline);
    }

    private CloseHandler closeHandler;

    void attachCloser(CloseHandler closeHandler) {
        this.closeHandler = closeHandler;
    }

    private static boolean localTuple(String value, String scheme, String app, String id) {
        try {
            URI uri = URI.create(value);
            String host = uri.getHost();
            return scheme.equalsIgnoreCase(uri.getScheme())
                    && ("127.0.0.1".equals(host)
                            || "localhost".equalsIgnoreCase(host)
                            || "::1".equals(host)
                            || "[::1]".equals(host))
                    && ("/" + app + "/" + id).equals(uri.getRawPath());
        } catch (IllegalArgumentException invalid) {
            return false;
        }
    }
}
