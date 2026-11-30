package com.streamfusion.platform.camera.locator;

import com.fasterxml.jackson.databind.JsonNode;
import com.streamfusion.platform.camera.access.adapter.CameraAccessContext;
import com.streamfusion.platform.camera.access.adapter.CameraAdapterDescriptor;
import com.streamfusion.platform.camera.access.adapter.CameraAdapterException;
import com.streamfusion.platform.camera.pojo.entity.CameraLocatorEntity;
import java.net.URI;
import org.springframework.stereotype.Component;

@Component
public class RtspStreamLocatorAdapter implements StreamLocatorAdapter {
    @Override
    public String type() {
        return "RTSP";
    }

    @Override
    public CameraAdapterDescriptor descriptor(String kind) {
        return new CameraAdapterDescriptor(
                "RTSP", "已知 RTSP 地址", "RTSP", "RTSP_URL", false, 100, false, "", "RTSP");
    }

    public record Configuration(
            String hostMode,
            String host,
            Integer port,
            String transport,
            String encodedPath,
            String rawQuery) {
        @Override
        public String toString() {
            return "RTSP configuration [redacted]";
        }
    }

    public static Configuration configuration(JsonNode config) {
        var mode = config.path("hostMode").textValue();
        var host = config.path("host").textValue();
        var port = config.path("port");
        var transport = config.path("transport").textValue();
        var path = config.path("encodedPath").textValue();
        var query = config.path("rawQuery").textValue();
        boolean validHost =
                "SOURCE".equals(mode)
                        ? config.path("host").isMissingNode() && port.isMissingNode()
                        : "EXPLICIT".equals(mode)
                                && host != null
                                && !host.isBlank()
                                && port.isIntegralNumber()
                                && port.canConvertToInt()
                                && port.intValue() >= 1
                                && port.intValue() <= 65535;
        if (!validHost
                || !"TCP".equals(transport)
                || path == null
                || !path.startsWith("/")
                || path.contains("?")
                || path.contains("#")
                || query == null
                || query.startsWith("?")
                || query.contains("#")) throw new CameraAdapterException("LOCATOR_INVALID");
        return new Configuration(
                mode, host, port.isMissingNode() ? null : port.intValue(), transport, path, query);
    }

    @Override
    public boolean acceptsEndpoint(String purpose) {
        return "RTSP".equals(purpose);
    }

    @Override
    public URI resolve(CameraLocatorEntity locator, JsonNode config, CameraAccessContext context) {
        var c = configuration(config);
        boolean source = "SOURCE".equals(c.hostMode());
        String host = source ? context.endpoint().getHost() : c.host();
        int port = source ? context.endpoint().getPort() : c.port();
        if (host == null || port == 0 || port > 65535)
            throw new CameraAdapterException("LOCATOR_INVALID");
        if (port < 0) port = 554;
        try {
            var uri =
                    URI.create(
                            "rtsp://"
                                    + (host.contains(":") && !host.startsWith("[")
                                            ? "[" + host + "]"
                                            : host)
                                    + ":"
                                    + port
                                    + c.encodedPath()
                                    + (c.rawQuery().isEmpty() ? "" : "?" + c.rawQuery()));
            if (!c.encodedPath().equals(uri.getRawPath())
                    || !java.util.Objects.equals(
                            c.rawQuery().isEmpty() ? null : c.rawQuery(), uri.getRawQuery())
                    || uri.getHost() == null
                    || uri.getRawUserInfo() != null
                    || uri.getRawFragment() != null
                    || uri.toASCIIString().length() > 8192)
                throw new CameraAdapterException("LOCATOR_INVALID");
            return uri;
        } catch (IllegalArgumentException ex) {
            throw new CameraAdapterException("LOCATOR_INVALID");
        }
    }
}
