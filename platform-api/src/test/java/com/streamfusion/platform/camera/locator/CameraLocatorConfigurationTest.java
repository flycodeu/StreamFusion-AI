package com.streamfusion.platform.camera.locator;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.streamfusion.platform.camera.config.CameraProperties;
import com.streamfusion.platform.camera.driver.dahua.DahuaCameraAccessAdapter;
import com.streamfusion.platform.camera.driver.hikplatform.HikPlatformApi;
import com.streamfusion.platform.camera.driver.hikplatform.HikPlatformCameraAccessAdapter;
import com.streamfusion.platform.camera.driver.hikvision.HikvisionCameraAccessAdapter;
import com.streamfusion.platform.camera.driver.onvif.OnvifCameraAccessAdapter;
import com.streamfusion.platform.camera.driver.registry.CameraAccessAdapterRegistry;
import com.streamfusion.platform.camera.driver.spi.CameraAccessCatalog;
import com.streamfusion.platform.camera.driver.spi.CameraAccessContext;
import com.streamfusion.platform.camera.driver.spi.CameraPlatformAccessAdapter;
import com.streamfusion.platform.camera.locator.entity.CameraLocatorEntity;
import com.streamfusion.platform.camera.source.CameraCryptoService;
import com.streamfusion.platform.camera.transport.http.CameraHttpTransport;
import com.streamfusion.platform.support.AccessDriverFixtures;
import java.net.URI;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class CameraLocatorConfigurationTest {
    @Test
    void unifiedEnvelopeRejectsCiphertextCopiedToAnotherProfileOrKind() {
        var properties = new CameraProperties();
        properties.setActiveKeyId("fixture");
        properties.setKeys(Map.of("fixture", "AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA="));
        var crypto = new CameraCryptoService(properties, new ObjectMapper());
        var row = new CameraLocatorEntity();
        row.setSourceId(701L);
        row.setProfileId(3103L);
        row.setLocatorKind("HIKVISION");
        var config = Map.of("profileToken", "302");
        CameraLocatorConfiguration.write(crypto, row, config);
        assertThat(CameraLocatorConfiguration.read(crypto, row)).isEqualTo(crypto.toNode(config));
        row.setProfileId(3104L);
        assertThatThrownBy(() -> CameraLocatorConfiguration.read(crypto, row))
                .hasMessage("LOCATOR_DECRYPT_FAILED");
        row.setProfileId(3103L);
        row.setLocatorKind("DAHUA");
        assertThatThrownBy(() -> CameraLocatorConfiguration.read(crypto, row))
                .hasMessage("LOCATOR_DECRYPT_FAILED");
    }

    private final CameraHttpTransport transport = mock(CameraHttpTransport.class);
    private final CameraAccessAdapterRegistry registry =
            AccessDriverFixtures.registry(
                    List.of(
                            new HikvisionCameraAccessAdapter(transport),
                            new DahuaCameraAccessAdapter(transport),
                            new OnvifCameraAccessAdapter(transport),
                            new HikPlatformCameraAccessAdapter(
                                    transport, new ObjectMapper(), mock(HikPlatformApi.class))));

    @Test
    void existingProtocolsRetainTheExactPersistentFieldNamesAndOpaqueIdentity() {
        assertThat(
                        registry.locatorConfiguration(
                                "3",
                                new CameraAccessCatalog.Locator(
                                        "HIKVISION", null, "AbC-101 ", null)))
                .isEqualTo(Map.of("profileToken", "AbC-101 "));
        assertThat(
                        registry.locatorConfiguration(
                                "Encode[2]",
                                new CameraAccessCatalog.Locator("DAHUA", null, "channel-3", 1)))
                .isEqualTo(Map.of("channelKey", "Encode[2]", "streamType", 1));
        assertThat(
                        registry.locatorConfiguration(
                                "camera-A",
                                new CameraAccessCatalog.Locator(
                                        "HIK_PLATFORM", null, "camera-A", 0)))
                .isEqualTo(Map.of("channelKey", "camera-A", "streamType", 0));
        assertThat(
                        registry.locatorConfiguration(
                                "door",
                                new CameraAccessCatalog.Locator(
                                        "ONVIF",
                                        null,
                                        "Profile-A",
                                        null,
                                        "http://www.onvif.org/ver20/media/wsdl",
                                        URI.create("http://192.0.2.10/media2"))))
                .isEqualTo(
                        Map.of(
                                "profileToken",
                                "Profile-A",
                                "serviceNamespace",
                                "http://www.onvif.org/ver20/media/wsdl",
                                "serviceEndpoint",
                                "http://192.0.2.10/media2"));
        verifyNoInteractions(transport);
    }

    @Test
    void malformedProtocolIdentityIsRejectedBeforeAnyPersistenceOrNetwork() {
        assertThatThrownBy(
                        () ->
                                registry.locatorConfiguration(
                                        "3",
                                        new CameraAccessCatalog.Locator(
                                                "HIKVISION", null, "bad\nidentity", null)))
                .isInstanceOf(RuntimeException.class);
        assertThatThrownBy(
                        () ->
                                registry.locatorConfiguration(
                                        "Encode[2]",
                                        new CameraAccessCatalog.Locator("DAHUA", null, null, 256)))
                .isInstanceOf(RuntimeException.class);
        assertThatThrownBy(
                        () ->
                                registry.locatorConfiguration(
                                        "door",
                                        new CameraAccessCatalog.Locator(
                                                "ONVIF",
                                                null,
                                                "Profile-A",
                                                null,
                                                "unsupported",
                                                URI.create("http://192.0.2.10/media"))))
                .isInstanceOf(RuntimeException.class);
        verifyNoInteractions(transport);
    }

    @Test
    void platformAndDeviceAuthenticationRequirementsStayDistinct() {
        registry.validateCredentials("HIKVISION", null, null);
        registry.validateCredentials("HIK_PLATFORM", "app-key", "app-secret");
        assertThatThrownBy(() -> registry.validateCredentials("HIK_PLATFORM", null, null))
                .isInstanceOf(RuntimeException.class);
        assertThatThrownBy(() -> registry.validateCredentials("HIKVISION", "user", null))
                .isInstanceOf(RuntimeException.class);
        assertThat(registry.platform("HIK_PLATFORM").descriptor().inputKind())
                .isEqualTo("PLATFORM_APPKEY");
        assertThatThrownBy(() -> registry.platform("HIKVISION"))
                .hasMessage("PROTOCOL_NOT_SUPPORTED");
    }

    @Test
    void hikPlatformRootKeepsPageOneRuleAndSafeNormalizedRegionShape() {
        var api = mock(HikPlatformApi.class);
        var adapter = new HikPlatformCameraAccessAdapter(transport, new ObjectMapper(), api);
        var context =
                new CameraAccessContext(
                        URI.create("https://192.0.2.10/artemis"),
                        "fixture",
                        "key",
                        "secret",
                        554,
                        () -> {});
        when(api.root(context))
                .thenReturn(
                        new ObjectMapper()
                                .createObjectNode()
                                .put("indexCode", "root-A")
                                .put("name", "Root"));
        assertThat(adapter.regions(context, null, 1, 25).items())
                .containsExactly(new CameraPlatformAccessAdapter.Region("root-A", null, "Root"));
        assertThatThrownBy(() -> adapter.regions(context, null, 2, 25))
                .isInstanceOf(com.streamfusion.platform.common.exception.BusinessException.class);
        verify(api).root(context);
        verifyNoMoreInteractions(api);
    }
}
