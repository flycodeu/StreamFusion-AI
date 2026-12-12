package com.streamfusion.platform.media.preview;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.streamfusion.platform.camera.config.CameraProperties;
import com.streamfusion.platform.camera.device.entity.CameraProfileEntity;
import com.streamfusion.platform.camera.driver.registry.StreamLocatorAdapterRegistry;
import com.streamfusion.platform.camera.driver.spi.StreamLocatorAdapter;
import com.streamfusion.platform.camera.locator.CameraStreamLocator;
import com.streamfusion.platform.camera.locator.entity.CameraLocatorEntity;
import com.streamfusion.platform.camera.locator.mapper.CameraLocatorMapper;
import com.streamfusion.platform.camera.network.CameraNetworkPolicy;
import com.streamfusion.platform.camera.source.CameraCryptoService;
import com.streamfusion.platform.camera.source.entity.CameraCredentialEntity;
import com.streamfusion.platform.camera.source.entity.CameraEndpointEntity;
import com.streamfusion.platform.camera.source.entity.CameraSourceEntity;
import com.streamfusion.platform.camera.source.mapper.CameraCredentialMapper;
import com.streamfusion.platform.camera.source.mapper.CameraEndpointMapper;
import com.streamfusion.platform.camera.source.mapper.CameraSourceMapper;
import com.streamfusion.platform.media.preview.source.PreviewLocatorService;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** Real local HMAC/encryption with mapper fixtures; never resolves or contacts a source. */
class PreviewConnectionKeyTest {
    private final CameraLocatorMapper locators = mock(CameraLocatorMapper.class);
    private final CameraSourceMapper sources = mock(CameraSourceMapper.class);
    private final CameraEndpointMapper endpoints = mock(CameraEndpointMapper.class);
    private final CameraCredentialMapper credentials = mock(CameraCredentialMapper.class);
    private final CameraNetworkPolicy rules = mock(CameraNetworkPolicy.class);
    private final StreamLocatorAdapter adapter = mock(StreamLocatorAdapter.class);
    private final CameraProfileEntity profile = new CameraProfileEntity();
    private final CameraSourceEntity source = new CameraSourceEntity();
    private final CameraEndpointEntity endpoint = new CameraEndpointEntity();
    private final CameraLocatorEntity locator = new CameraLocatorEntity();
    private final CameraCredentialEntity credential = new CameraCredentialEntity();
    private final CameraProperties properties = new CameraProperties();
    private CameraCryptoService crypto;
    private CameraStreamLocator streams;
    private PreviewLocatorService service;

    @BeforeEach
    void setup() {
        properties.setNetworkPolicies(Map.of("LAN", new CameraProperties.NetworkPolicy()));
        properties.setActiveKeyId("testkey");
        properties.setKeys(Map.of("testkey", "AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA="));
        crypto = new CameraCryptoService(properties, new ObjectMapper().findAndRegisterModules());
        profile.setId(20L);
        profile.setSourceId(30L);
        profile.setChannelId(10L);
        profile.setVersion(0L);
        profile.setEnabled(true);
        source.setId(30L);
        source.setEnabled(true);
        source.setVersion(0L);
        source.setNetworkPolicyKey("LAN");
        source.setRtspPort(554);
        source.setAdapterType("RTSP");
        endpoint.setId(31L);
        endpoint.setSourceId(30L);
        endpoint.setPurpose("RTSP");
        endpoint.setScheme("rtsp");
        // The reserved domain also makes unintended resolution an honest test failure.
        endpoint.setHost("camera.invalid");
        endpoint.setPort(554);
        endpoint.setBasePath("/");
        endpoint.setAuthMode("BASIC");
        endpoint.setCredentialId(40L);
        endpoint.setTlsPolicy("SYSTEM_CA");
        endpoint.setCreatedAt(LocalDateTime.of(2026, 10, 16, 0, 0));
        locator.setProfileId(20L);
        locator.setSourceId(30L);
        locator.setLocatorKind("RTSP");
        locator.setEndpointPurpose("RTSP");
        locator.setIdentityDigest(new byte[32]);
        setLocatorSecret("/private-camera-path");
        credential.setId(40L);
        credential.setSourceId(30L);
        credential.setPurpose("RTSP");
        setCredentialSecret("private-password");
        when(locators.withProfile(20L)).thenReturn(locator);
        when(sources.selectById(30L)).thenReturn(source);
        when(endpoints.selectOne(any())).thenReturn(endpoint);
        when(credentials.selectById(40L)).thenReturn(credential);
        when(adapter.type()).thenReturn("RTSP");
        when(adapter.acceptsEndpoint("RTSP")).thenReturn(true);
        when(adapter.forwardSourceCredentials()).thenReturn(true);
        streams =
                new CameraStreamLocator(
                        locators,
                        sources,
                        endpoints,
                        credentials,
                        crypto,
                        properties,
                        new StreamLocatorAdapterRegistry(List.of(adapter)));
        service = new PreviewLocatorService(streams, rules, null);
        // Adapter type registration is construction only, not connection-key work.
        clearInvocations(adapter);
    }

    @AfterEach
    void closeWithoutResolvingOrConsultingDestinationRules() {
        service.close();
        verify(adapter, never()).resolve(any(), any(), any());
        verifyNoInteractions(rules);
    }

    @Test
    void identicalConfigurationReturnsAStableOpaqueKeyWithoutResolvingPlayback() {
        String first = service.connectionKey(profile.streamProfile());
        assertThat(service.connectionKey(profile.streamProfile())).isEqualTo(first);
        assertThat(first)
                .matches("testkey\\.[A-Za-z0-9_-]{43}")
                .doesNotContain(
                        "camera.invalid",
                        "private-camera-path",
                        "private-password",
                        "private-user");
        verify(locators, times(2)).withProfile(20L);
        verify(sources, times(2)).selectById(30L);
        verify(endpoints, times(2)).selectOne(any());
        verify(credentials, times(2)).selectById(40L);
    }

    @Test
    void dispatchChecksMediaCredentialForwardingWithoutOpeningTheStream() {
        var stream = profile.streamProfile();
        var info = streams.connectionInfo(stream);
        assertThat(info.fingerprint()).isEqualTo(service.connectionKey(stream));
        assertThat(info.forwardsCredentials()).isTrue();
        when(adapter.forwardSourceCredentials()).thenReturn(false);
        assertThat(streams.connectionInfo(stream).forwardsCredentials()).isFalse();
        when(adapter.forwardSourceCredentials()).thenReturn(true);
        endpoint.setCredentialId(null);
        assertThat(streams.connectionInfo(stream).forwardsCredentials()).isFalse();
    }

    @Test
    void credentialCiphertextAndEncryptionMetadataInvalidateTheSharedConnectionKey() {
        assertChanges(() -> setCredentialSecret("replacement-password"));
        assertChanges(() -> credential.setSecretCiphertext(new byte[] {1, 2, 3}));
        assertChanges(() -> credential.setSecretNonce(new byte[12]));
        assertChanges(() -> credential.setSecretTag(new byte[16]));
        assertChanges(() -> credential.setEncryptionKeyId("retained-key"));
    }

    @Test
    void credentialsRotatedAfterReservationAreRejectedBeforeContactingTheSource() {
        String reservedKey = service.connectionKey(profile.streamProfile());
        setCredentialSecret("replacement-password");

        assertThatThrownBy(
                        () ->
                                service.resolve(
                                        profile.streamProfile(),
                                        reservedKey,
                                        () -> {},
                                        PreviewDeadline.after(Duration.ofSeconds(2))))
                .isInstanceOf(PreviewFailure.class)
                .hasMessage("CONFIGURATION_CHANGED");
    }

    @Test
    void endpointAndTlsConfigurationChangesInvalidateTheKey() {
        assertChanges(() -> endpoint.setHost("replacement.invalid"));
        assertChanges(() -> endpoint.setPort(8554));
        assertChanges(() -> endpoint.setBasePath("/other"));
        assertChanges(() -> endpoint.setAuthMode("NONE"));
        assertChanges(() -> endpoint.setTlsPolicy("CUSTOM_CA"));
        assertChanges(() -> endpoint.setCaBundleKey("replacement-ca"));
        assertChanges(() -> endpoint.setCertSha256(new byte[32]));
    }

    @Test
    void locatorSecretsAndRoutingChangesInvalidateTheKey() {
        assertChanges(() -> setLocatorSecret("/replacement-path"));
        assertChanges(
                () ->
                        com.streamfusion.platform.camera.locator.CameraLocatorConfiguration.write(
                                crypto,
                                locator,
                                Map.of(
                                        "hostMode",
                                        "EXPLICIT",
                                        "host",
                                        "different.invalid",
                                        "port",
                                        9554,
                                        "transport",
                                        "TCP",
                                        "encodedPath",
                                        "/replacement-path",
                                        "rawQuery",
                                        "")));
        locator.setConfigCiphertext(new byte[] {4, 5, 6});
        assertThatThrownBy(() -> service.connectionKey(profile.streamProfile()))
                .hasMessage("LOCATOR_DECRYPT_FAILED");
    }

    @Test
    void editingMetadataDoesNotChangeHowTheStreamIsOpened() {
        var before = service.connectionKey(profile.streamProfile());
        source.setVersion(1L);
        source.setRemark("changed");
        source.setName("changed");
        profile.setVersion(1L);
        profile.setLabel("changed");
        var updated = LocalDateTime.now();
        endpoint.setUpdatedAt(updated);
        locator.setUpdatedAt(updated);
        credential.setUpdatedAt(updated);
        setLocatorSecret("/private-camera-path");
        assertThat(service.connectionKey(profile.streamProfile())).isEqualTo(before);
    }

    @Test
    void sourceAddressDoesNotOverrideAFixedRtspDestination() {
        var rtsp = new com.streamfusion.platform.camera.driver.rtsp.RtspStreamLocatorAdapter();
        var direct =
                new CameraStreamLocator(
                        locators,
                        sources,
                        endpoints,
                        credentials,
                        crypto,
                        properties,
                        new StreamLocatorAdapterRegistry(List.of(rtsp)));
        com.streamfusion.platform.camera.locator.CameraLocatorConfiguration.write(
                crypto,
                locator,
                Map.of(
                        "hostMode",
                        "EXPLICIT",
                        "host",
                        "fixed.invalid",
                        "port",
                        8554,
                        "fixedEndpoint",
                        true,
                        "transport",
                        "TCP",
                        "encodedPath",
                        "/path",
                        "rawQuery",
                        ""));
        var before = direct.connectionKey(profile.streamProfile());
        endpoint.setHost("new.invalid");
        endpoint.setPort(9000);
        assertThat(direct.connectionKey(profile.streamProfile())).isEqualTo(before);
        setCredentialSecret("rotated");
        assertThat(direct.connectionKey(profile.streamProfile())).isNotEqualTo(before);
    }

    @Test
    void destinationRulesMatterEvenIfThePolicyKeyStaysTheSame() {
        var policy = properties.getNetworkPolicies().get("LAN");
        assertChanges(() -> policy.setCidrs(List.of("10.0.0.0/8")));
        assertChanges(() -> policy.setHosts(List.of("camera.invalid", "second.invalid")));
        var before = service.connectionKey(profile.streamProfile());
        policy.setName("renamed");
        policy.setHosts(List.of("second.invalid", "camera.invalid"));
        assertThat(service.connectionKey(profile.streamProfile())).isEqualTo(before);
    }

    @Test
    void networkConfigurationChangesInvalidateTheKey() {
        assertChanges(() -> source.setNetworkPolicyKey("OTHER_LAN"));
        assertChanges(() -> source.setRtspPort(8554));
    }

    @Test
    void disabledOrMissingSourceNeverGetsAReusableKey() {
        profile.setEnabled(false);
        assertThatThrownBy(() -> service.connectionKey(profile.streamProfile()))
                .hasMessage("PROFILE_DISABLED");
        profile.setEnabled(true);
        source.setEnabled(false);
        assertThatThrownBy(() -> service.connectionKey(profile.streamProfile()))
                .isInstanceOf(PreviewFailure.class)
                .hasMessage("LOCATOR_NOT_CONFIGURED");
        when(sources.selectById(30L)).thenReturn(null);
        assertThatThrownBy(() -> service.connectionKey(profile.streamProfile()))
                .hasMessage("LOCATOR_NOT_CONFIGURED");
        verifyNoInteractions(endpoints, credentials);
    }

    @Test
    void missingOrForeignCredentialsAreRejectedRatherThanSharingAnUnauthenticatedKey() {
        when(credentials.selectById(40L)).thenReturn(null);
        assertThatThrownBy(() -> service.connectionKey(profile.streamProfile()))
                .isInstanceOf(PreviewFailure.class)
                .hasMessage("LOCATOR_INVALID");
        credential.setSourceId(99L);
        when(credentials.selectById(40L)).thenReturn(credential);
        assertThatThrownBy(() -> service.connectionKey(profile.streamProfile()))
                .hasMessage("LOCATOR_INVALID");
    }

    @Test
    void missingLocatorEndpointAndForeignLocatorFailClosed() {
        when(locators.withProfile(20L)).thenReturn(null);
        assertThatThrownBy(() -> service.connectionKey(profile.streamProfile()))
                .hasMessage("LOCATOR_NOT_CONFIGURED");
        when(locators.withProfile(20L)).thenReturn(locator);
        locator.setSourceId(99L);
        assertThatThrownBy(() -> service.connectionKey(profile.streamProfile()))
                .hasMessage("LOCATOR_INVALID");
        locator.setSourceId(30L);
        when(endpoints.selectOne(any())).thenReturn(null);
        assertThatThrownBy(() -> service.connectionKey(profile.streamProfile()))
                .hasMessage("LOCATOR_NOT_CONFIGURED");
    }

    private void assertChanges(Runnable mutation) {
        String before = service.connectionKey(profile.streamProfile());
        mutation.run();
        String after = service.connectionKey(profile.streamProfile());
        assertThat(after).isNotEqualTo(before);
        assertThat(service.connectionKey(profile.streamProfile())).isEqualTo(after);
    }

    private void setCredentialSecret(String password) {
        var secret =
                crypto.encrypt(
                        "camera_source_credential/30/40/RTSP",
                        Map.of("username", "private-user", "password", password),
                        16000);
        credential.setSecretCiphertext(secret.ciphertext());
        credential.setSecretNonce(secret.nonce());
        credential.setSecretTag(secret.tag());
        credential.setEncryptionKeyId(secret.keyId());
    }

    private void setLocatorSecret(String path) {
        var secret =
                crypto.encrypt(
                        "camera_profile_locator/30/20/RTSP",
                        Map.of(
                                "hostMode",
                                "SOURCE",
                                "transport",
                                "TCP",
                                "encodedPath",
                                path,
                                "rawQuery",
                                ""),
                        16000);
        locator.setConfigCiphertext(secret.ciphertext());
        locator.setConfigNonce(secret.nonce());
        locator.setConfigTag(secret.tag());
        locator.setConfigKeyId(secret.keyId());
    }
}
