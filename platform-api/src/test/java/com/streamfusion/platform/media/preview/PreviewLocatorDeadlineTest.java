package com.streamfusion.platform.media.preview;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.streamfusion.platform.camera.config.CameraProperties;
import com.streamfusion.platform.camera.device.entity.CameraProfileEntity;
import com.streamfusion.platform.camera.driver.registry.StreamLocatorAdapterRegistry;
import com.streamfusion.platform.camera.driver.spi.CameraAccessContext;
import com.streamfusion.platform.camera.driver.spi.StreamLocatorAdapter;
import com.streamfusion.platform.camera.driver.url.UrlStreamLocatorAdapter;
import com.streamfusion.platform.camera.locator.CameraStreamLocator;
import com.streamfusion.platform.camera.locator.entity.CameraLocatorEntity;
import com.streamfusion.platform.camera.locator.mapper.CameraLocatorMapper;
import com.streamfusion.platform.camera.network.CameraNetworkPolicy;
import com.streamfusion.platform.camera.source.CameraCryptoService;
import com.streamfusion.platform.camera.source.CameraSourceRules;
import com.streamfusion.platform.camera.source.entity.CameraEndpointEntity;
import com.streamfusion.platform.camera.source.entity.CameraSourceEntity;
import com.streamfusion.platform.camera.source.mapper.CameraCredentialMapper;
import com.streamfusion.platform.camera.source.mapper.CameraEndpointMapper;
import com.streamfusion.platform.camera.source.mapper.CameraSourceMapper;
import com.streamfusion.platform.media.preview.source.PreviewLocatorService;
import java.net.URI;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class PreviewLocatorDeadlineTest {
    private static final String CONNECTION_KEY = "connection-1";
    final CameraLocatorMapper locators = mock(CameraLocatorMapper.class);
    final CameraSourceMapper sources = mock(CameraSourceMapper.class);
    final CameraEndpointMapper endpoints = mock(CameraEndpointMapper.class);
    final CameraCredentialMapper credentials = mock(CameraCredentialMapper.class);
    final CameraCryptoService crypto = mock(CameraCryptoService.class);
    final CameraNetworkPolicy rules = mock(CameraNetworkPolicy.class);
    final StreamLocatorAdapter adapter = mock(StreamLocatorAdapter.class);
    final Runnable authorization = mock(Runnable.class);
    final CameraProfileEntity profile = new CameraProfileEntity();
    PreviewLocatorService service;

    @BeforeEach
    void setup() {
        profile.setId(20L);
        profile.setEnabled(true);
        profile.setSourceId(30L);
        var locator = new CameraLocatorEntity();
        locator.setProfileId(20L);
        locator.setSourceId(30L);
        locator.setLocatorKind("RTSP");
        locator.setEndpointPurpose("RTSP");
        locator.setConfigKeyId("fixture");
        locator.setConfigNonce(new byte[12]);
        locator.setConfigTag(new byte[16]);
        locator.setConfigCiphertext(new byte[] {1});
        var source = new CameraSourceEntity();
        source.setId(30L);
        source.setEnabled(true);
        source.setAdapterType("RTSP");
        source.setNetworkPolicyKey("LAN");
        var endpoint = new CameraEndpointEntity();
        endpoint.setHost("127.0.0.1");
        endpoint.setPort(554);
        endpoint.setScheme("rtsp");
        when(locators.withProfile(20L)).thenReturn(locator);
        when(sources.selectById(30L)).thenReturn(source);
        when(endpoints.selectOne(any())).thenReturn(endpoint);
        when(crypto.decrypt(anyString(), any())).thenReturn(new ObjectMapper().createObjectNode());
        when(crypto.sign(eq("preview-connection"), any())).thenReturn(CONNECTION_KEY);
        when(adapter.type()).thenReturn("RTSP");
        when(adapter.acceptsEndpoint("RTSP")).thenReturn(true);
        when(adapter.resolve(any(), any(), any())).thenReturn(URI.create("rtsp://127.0.0.1/live"));
        useDriver(adapter);
    }

    private void useDriver(StreamLocatorAdapter driver) {
        if (service != null) service.close();
        service =
                new PreviewLocatorService(
                        new CameraStreamLocator(
                                locators,
                                sources,
                                endpoints,
                                credentials,
                                crypto,
                                new CameraProperties(),
                                new StreamLocatorAdapterRegistry(List.of(driver))),
                        rules,
                        null);
    }

    @AfterEach
    void close() {
        service.close();
    }

    @Test
    void pinnedHlsRetainsTheOriginalHostAndSignedQueryForMixedCaseHttps() {
        var locator = locators.withProfile(20L);
        locator.setLocatorKind("HLS");
        locator.setEndpointPurpose("STREAM");
        sources.selectById(30L).setAdapterType("HLS");
        var endpoint = endpoints.selectOne(null);
        endpoint.setScheme("https");
        endpoint.setPurpose("STREAM");
        endpoint.setPort(443);
        when(crypto.decrypt(anyString(), any()))
                .thenReturn(
                        new ObjectMapper()
                                .createObjectNode()
                                .put("uri", "HTTPS://localhost/live.m3u8?key=a%2Fb%3D&n=1"));
        useDriver(new UrlStreamLocatorAdapter());
        var uri = resolve(PreviewDeadline.after(Duration.ofSeconds(2))).uri();
        assertThat(uri.getHost()).isNotEqualTo("localhost");
        assertThat(uri.getScheme()).isEqualTo("https");
        assertThat(uri.getPort()).isEqualTo(443);
        assertThat(uri.getRawQuery()).isEqualTo("key=a%2Fb%3D&n=1");
        assertThat(uri.getRawFragment()).isEqualTo("sf-origin=localhost");
    }

    @Test
    void platformSigningCredentialsAreNeverAttachedToTheReturnedRtspAddress() {
        var locator = locators.withProfile(20L);
        locator.setLocatorKind("HIK_PLATFORM");
        locator.setEndpointPurpose("PLATFORM_HTTP");
        sources.selectById(30L).setAdapterType("HIK_PLATFORM");
        when(adapter.acceptsEndpoint("PLATFORM_HTTP")).thenReturn(true);
        var endpoint = endpoints.selectOne(null);
        endpoint.setScheme("https");
        endpoint.setCredentialId(40L);
        var credential =
                new com.streamfusion.platform.camera.source.entity.CameraCredentialEntity();
        credential.setId(40L);
        credential.setSourceId(30L);
        credential.setPurpose("PLATFORM_HTTP");
        when(credentials.selectById(40L)).thenReturn(credential);
        when(crypto.decrypt(startsWith("camera_source_credential/"), any()))
                .thenReturn(
                        new ObjectMapper()
                                .createObjectNode()
                                .put("username", "private-appkey")
                                .put("password", "private-appsecret"));
        when(adapter.type()).thenReturn("HIK_PLATFORM");
        useDriver(adapter);
        var uri = resolve(PreviewDeadline.after(Duration.ofSeconds(2))).uri();
        assertThat(uri.getRawUserInfo()).isNull();
        assertThat(uri.toString()).doesNotContain("private-appkey", "private-appsecret");
        verify(adapter)
                .resolve(
                        any(),
                        any(),
                        argThat(
                                c ->
                                        "private-appkey".equals(c.username())
                                                && "private-appsecret".equals(c.password())));
    }

    @Test
    void adapterReceivesRemainingCreationBudgetInsteadOfANewTenSeconds() {
        var deadline = PreviewDeadline.after(Duration.ofSeconds(2));
        when(adapter.resolve(any(), any(), any()))
                .thenAnswer(
                        invocation -> {
                            CameraAccessContext context = invocation.getArgument(2);
                            long remaining = context.deadlineNanos() - System.nanoTime();
                            assertThat(remaining)
                                    .isPositive()
                                    .isLessThan(TimeUnit.SECONDS.toNanos(2));
                            context.checkAuthorization().run();
                            return URI.create("rtsp://127.0.0.1/live");
                        });
        assertThat(resolve(deadline).uri().getHost()).isEqualTo("127.0.0.1");
        verify(authorization, times(3)).run();
    }

    @Test
    void cancelledBudgetNeverReadsLocatorsOrStartsNetworkWork() {
        var deadline = PreviewDeadline.after(Duration.ofSeconds(2));
        deadline.cancel();
        assertThatThrownBy(() -> resolve(deadline)).hasMessage("CANCELLED");
        verifyNoInteractions(locators, sources, endpoints, credentials, crypto, authorization);
    }

    @Test
    void cancellationAfterAdapterDoesNotProceedToDnsOrReturnAnAddress() {
        var deadline = PreviewDeadline.after(Duration.ofSeconds(2));
        when(adapter.resolve(any(), any(), any()))
                .thenAnswer(
                        invocation -> {
                            deadline.cancel();
                            return URI.create("rtsp://127.0.0.1/live");
                        });
        assertThatThrownBy(() -> resolve(deadline)).hasMessage("CANCELLED");
        verifyNoInteractions(rules);
    }

    @Test
    void rejectedStoredDestinationReturnsAnActionablePreviewReason() {
        when(adapter.resolve(any(), any(), any())).thenReturn(URI.create("rtsp://192.0.2.25/live"));
        when(rules.host("192.0.2.25", "LAN")).thenThrow(CameraSourceRules.invalid());

        assertThatThrownBy(() -> resolve(PreviewDeadline.after(Duration.ofSeconds(2))))
                .isInstanceOf(PreviewFailure.class)
                .hasMessage("DESTINATION_REJECTED");
        verify(rules).host("192.0.2.25", "LAN");
    }

    private PreviewLocatorService.Resolved resolve(PreviewDeadline deadline) {
        return service.resolve(profile.streamProfile(), CONNECTION_KEY, authorization, deadline);
    }
}
