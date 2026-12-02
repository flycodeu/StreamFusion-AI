package com.streamfusion.platform.media.runtime.service;

import com.streamfusion.platform.media.runtime.model.MediaRuntimeSnapshot.Port;
import java.io.IOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/** ZLM config.ini 有界读取与端口/API 端点解析器。 */
final class ZlmIniConfigReader {
    private static final int MAX_CONFIG_BYTES = 262_144;

    private ZlmIniConfigReader() {}

    static RuntimeProbe.ZlmConfig read(Path config) throws IOException {
        if (Files.size(config) > MAX_CONFIG_BYTES) throw new IOException("Config exceeds limit");
        byte[] bytes;
        try (var input = Files.newInputStream(config)) {
            bytes = input.readNBytes(MAX_CONFIG_BYTES + 1);
        }
        if (bytes.length > MAX_CONFIG_BYTES) throw new IOException("Config exceeds limit");
        Map<String, String> values = parseIni(new String(bytes, StandardCharsets.UTF_8));
        List<Port> ports = new ArrayList<>();
        addPort(ports, "HTTP", values, "http.port", 80);
        addPort(ports, "HTTPS", values, "http.sslport", 0);
        addPort(ports, "RTSP", values, "rtsp.port", 554);
        addPort(ports, "RTMP", values, "rtmp.port", 1935);
        addPort(ports, "WEBRTC_UDP", values, "rtc.port", 8000);
        addPort(
                ports,
                "WEBRTC_TCP",
                values,
                values.containsKey("rtc.tcpport") ? "rtc.tcpport" : "rtc.tcp.port",
                8000);
        int httpPort = number(values, "http.port", 80);
        URI api = httpPort > 0 ? URI.create("http://127.0.0.1:" + httpPort) : null;
        return new RuntimeProbe.ZlmConfig(
                api, values.getOrDefault("api.secret", ""), ports, values.get("ffmpeg.bin"));
    }

    static Map<String, String> parseIni(String input) {
        Map<String, String> values = new HashMap<>();
        String section = "";
        for (String raw : input.split("\\R")) {
            String line = raw.strip().replace("\uFEFF", "");
            if (line.isEmpty() || line.startsWith(";") || line.startsWith("#")) continue;
            if (line.startsWith("[") && line.endsWith("]")) {
                section = line.substring(1, line.length() - 1).strip().toLowerCase(Locale.ROOT);
                continue;
            }
            int split = line.indexOf('=');
            if (split <= 0) continue;
            String key = line.substring(0, split).strip().toLowerCase(Locale.ROOT);
            values.put(
                    section.isEmpty() ? key : section + "." + key,
                    line.substring(split + 1).strip());
        }
        return values;
    }

    private static void addPort(
            List<Port> ports,
            String protocol,
            Map<String, String> values,
            String key,
            int fallback) {
        int port = number(values, key, fallback);
        if (port > 0) ports.add(new Port(protocol, port, null));
    }

    private static int number(Map<String, String> values, String key, int fallback) {
        int value = Integer.parseInt(values.getOrDefault(key, Integer.toString(fallback)));
        if (value < 0 || value > 65535)
            throw new IllegalArgumentException("Invalid configured port");
        return value;
    }
}
