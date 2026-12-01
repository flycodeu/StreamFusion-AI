package com.streamfusion.platform.media.preview.media;

import com.fasterxml.jackson.databind.JsonNode;
import com.streamfusion.platform.media.preview.PreviewFailure;
import com.streamfusion.platform.media.preview.PreviewModels;
import com.streamfusion.platform.media.preview.media.PreviewMediaGateway.RawVideo;
import com.streamfusion.platform.media.preview.media.PreviewMediaGateway.Stream;
import java.time.Instant;

/** Maps ZLM observations to the media fields consumed by preview and patrol. */
final class ZlmPreviewResponses {
    static final String VHOST = "__defaultVhost__";

    private ZlmPreviewResponses() {}

    static RawVideo rawVideo(Stream source, JsonNode proxy, JsonNode media) {
        if (!proxy.isObject()
                || !proxy.path("status").isIntegralNumber()
                || proxy.path("status").asInt(-1) != 0
                || !proxy.path("rePullCount").isIntegralNumber()
                || proxy.path("rePullCount").asLong(-1) != 0
                || !media.isArray()) throw new PreviewFailure("MEDIA_EVIDENCE_INSUFFICIENT");
        var src = proxy.path("src");
        if (!source.app().equals(src.path("app").asText())
                || !source.id().equals(src.path("stream").asText())
                || !VHOST.equals(src.path("vhost").asText()))
            throw new PreviewFailure("MEDIA_EVIDENCE_INSUFFICIENT");
        JsonNode rtsp = null;
        for (var item : media) {
            if (!"rtsp".equals(item.path("schema").asText())) continue;
            if (rtsp != null
                    || !source.app().equals(item.path("app").asText())
                    || !source.id().equals(item.path("stream").asText())
                    || !VHOST.equals(item.path("vhost").asText()))
                throw new PreviewFailure("MEDIA_EVIDENCE_INSUFFICIENT");
            rtsp = item;
        }
        if (rtsp == null
                || !rtsp.path("createStamp").isIntegralNumber()
                || !rtsp.path("createStamp").canConvertToLong()
                || rtsp.path("createStamp").asLong(0) <= 0)
            throw new PreviewFailure("MEDIA_EVIDENCE_INSUFFICIENT");
        JsonNode video = null;
        for (var track : proxy.path("tracks")) {
            if (track.path("codec_type").asInt(-1) != 0) continue;
            if (video != null) throw new PreviewFailure("MEDIA_EVIDENCE_INSUFFICIENT");
            video = track;
        }
        if (video == null
                || !video.path("ready").asBoolean(false)
                || !video.path("frames").isIntegralNumber()
                || !video.path("frames").canConvertToLong()
                || video.path("frames").asLong(-1) < 0
                || !video.path("codec_id").isIntegralNumber()
                || video.path("codec_id_name").asText().isBlank()
                || video.path("width").asInt(0) < 1
                || video.path("height").asInt(0) < 1)
            throw new PreviewFailure("MEDIA_EVIDENCE_INSUFFICIENT");
        String identity =
                video.path("codec_id").asInt()
                        + ":"
                        + video.path("codec_id_name").asText()
                        + ":"
                        + video.path("width").asInt()
                        + "x"
                        + video.path("height").asInt()
                        + (video.path("index").isIntegralNumber()
                                ? ":" + video.path("index").asLong()
                                : "");
        return new RawVideo(
                source.proxyKey() + ":" + rtsp.path("createStamp").asLong(),
                identity,
                video.path("frames").asLong(),
                Instant.now());
    }

    static PreviewModels.Stats stats(JsonNode values) {
        if (!values.isArray() || values.isEmpty())
            return new PreviewModels.Stats(
                    "UNAVAILABLE", null, null, null, null, null, null, Instant.now());
        JsonNode media = values.get(0), video = null;
        for (var track : media.path("tracks")) {
            if (track.path("codec_type").asInt(-1) == 0 && track.path("ready").asBoolean(false)) {
                video = track;
                break;
            }
        }
        if (video == null)
            return new PreviewModels.Stats(
                    "UNAVAILABLE", null, null, null, null, null, null, Instant.now());
        return new PreviewModels.Stats(
                "READY",
                normalizeCodec(video.path("codec_id_name").asText()),
                integer(video, "width"),
                integer(video, "height"),
                decimal(video, "fps"),
                media.has("bytesSpeed") ? media.path("bytesSpeed").asDouble() * 8 / 1000 : null,
                integer(media, "totalReaderCount"),
                Instant.now());
    }

    static String normalizeCodec(String codec) {
        return switch (codec.toUpperCase(java.util.Locale.ROOT).replace(".", "")) {
            case "H264", "AVC" -> "H264";
            case "H265", "HEVC" -> "H265";
            default -> codec.toUpperCase(java.util.Locale.ROOT);
        };
    }

    private static Integer integer(JsonNode value, String key) {
        return value.has(key) ? value.path(key).asInt() : null;
    }

    private static Double decimal(JsonNode value, String key) {
        return value.has(key) ? value.path(key).asDouble() : null;
    }
}
