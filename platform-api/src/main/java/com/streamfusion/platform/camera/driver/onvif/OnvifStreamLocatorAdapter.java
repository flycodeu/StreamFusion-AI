package com.streamfusion.platform.camera.driver.onvif;

import static com.streamfusion.platform.camera.access.adapter.CameraXml.*;
import static com.streamfusion.platform.camera.driver.onvif.OnvifCameraAccessAdapter.*;

import com.fasterxml.jackson.databind.JsonNode;
import com.streamfusion.platform.camera.access.adapter.CameraAccessContext;
import com.streamfusion.platform.camera.access.adapter.CameraAdapterException;
import com.streamfusion.platform.camera.access.adapter.CameraHttpTransport;
import com.streamfusion.platform.camera.locator.StreamLocatorAdapter;
import com.streamfusion.platform.camera.pojo.entity.CameraLocatorEntity;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import org.springframework.stereotype.Component;

/** Uses the exact Media1/Media2 service and profile token saved during discovery. */
@Component
public class OnvifStreamLocatorAdapter implements StreamLocatorAdapter {
    private final CameraHttpTransport transport;

    public OnvifStreamLocatorAdapter(CameraHttpTransport transport) {
        this.transport = transport;
    }

    @Override
    public String type() {
        return "ONVIF";
    }

    @Override
    public boolean acceptsEndpoint(String purpose) {
        return "ONVIF".equals(purpose) || "DEVICE_HTTP".equals(purpose);
    }

    @Override
    public URI resolve(CameraLocatorEntity locator, JsonNode config, CameraAccessContext context) {
        String namespace = config.path("serviceNamespace").asText();
        URI endpoint = endpoint(config, context);
        String token = config.path("profileToken").asText();
        String content =
                MEDIA2.equals(namespace)
                        ? "<m:Protocol>RTSP</m:Protocol><m:ProfileToken>"
                                + escape(token)
                                + "</m:ProfileToken>"
                        : "<m:StreamSetup><tt:Stream>RTP-Unicast</tt:Stream><tt:Transport><tt:Protocol>RTSP</tt:Protocol></tt:Transport></m:StreamSetup><m:ProfileToken>"
                                + escape(token)
                                + "</m:ProfileToken>";
        String envelope =
                "<s:Envelope xmlns:s=\"http://www.w3.org/2003/05/soap-envelope\" xmlns:m=\""
                        + namespace
                        + "\" xmlns:tt=\"http://www.onvif.org/ver10/schema\"><s:Header>"
                        + security(context)
                        + "</s:Header><s:Body><m:GetStreamUri>"
                        + content
                        + "</m:GetStreamUri></s:Body></s:Envelope>";
        byte[] response =
                transport
                        .open(context)
                        .post(
                                endpoint,
                                envelope.getBytes(StandardCharsets.UTF_8),
                                "application/soap+xml; charset=utf-8; action=\""
                                        + namespace
                                        + "/GetStreamUri\"",
                                Map.of(),
                                true);
        var document = parse(response);
        checkSoapFault(document);
        var values = all(document, "Uri");
        if (values.size() != 1) throw new CameraAdapterException("LOCATOR_INVALID");
        return transport.streamUri(context, values.getFirst().getTextContent().strip());
    }

    @Override
    public boolean requiresLiveResolution() {
        return true;
    }

    @Override
    public void validateConfiguration(JsonNode config, CameraAccessContext context) {
        endpoint(config, context);
    }

    private static URI endpoint(JsonNode config, CameraAccessContext context) {
        String namespace = config.path("serviceNamespace").textValue();
        String token = config.path("profileToken").textValue();
        String address = config.path("serviceEndpoint").textValue();
        if (!(MEDIA.equals(namespace) || MEDIA2.equals(namespace))
                || token == null
                || token.isBlank()
                || token.length() > 1024
                || token.codePoints().anyMatch(Character::isISOControl)
                || address == null
                || address.isBlank())
            throw new CameraAdapterException("ONVIF_MEDIA_NOT_CONFIGURED");
        try {
            URI service = URI.create(address);
            if (service.getHost() != null
                    && service.getHost().equalsIgnoreCase(context.endpoint().getHost())
                    && service.getRawUserInfo() == null
                    && service.getRawFragment() == null
                    && service.toASCIIString().length() <= 8192
                    && service.getPort() != 0
                    && service.getPort() <= 65535
                    && ("https".equals(service.getScheme())
                            || ("http".equals(service.getScheme())
                                    && !"https".equals(context.endpoint().getScheme()))))
                return service;
        } catch (IllegalArgumentException ex) {
            throw new CameraAdapterException("LOCATOR_INVALID");
        }
        throw new CameraAdapterException("LOCATOR_INVALID");
    }
}
