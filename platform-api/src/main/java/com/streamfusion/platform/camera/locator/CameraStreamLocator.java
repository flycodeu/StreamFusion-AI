package com.streamfusion.platform.camera.locator;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.fasterxml.jackson.databind.JsonNode;
import com.streamfusion.platform.camera.config.CameraProperties;
import com.streamfusion.platform.camera.device.service.CameraStreamProfile;
import com.streamfusion.platform.camera.driver.registry.StreamLocatorAdapterRegistry;
import com.streamfusion.platform.camera.driver.spi.CameraAccessContext;
import com.streamfusion.platform.camera.driver.spi.CameraAdapterException;
import com.streamfusion.platform.camera.locator.entity.CameraLocatorEntity;
import com.streamfusion.platform.camera.locator.mapper.CameraLocatorMapper;
import com.streamfusion.platform.camera.protocol.CameraStreamProtocol;
import com.streamfusion.platform.camera.source.CameraCryptoService;
import com.streamfusion.platform.camera.source.entity.CameraCredentialEntity;
import com.streamfusion.platform.camera.source.entity.CameraEndpointEntity;
import com.streamfusion.platform.camera.source.entity.CameraSourceEntity;
import com.streamfusion.platform.camera.source.mapper.CameraCredentialMapper;
import com.streamfusion.platform.camera.source.mapper.CameraEndpointMapper;
import com.streamfusion.platform.camera.source.mapper.CameraSourceMapper;
import java.net.URI;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.function.LongSupplier;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

/** Owns profile connection identity, stored credentials and on-demand protocol resolution. */
@Service
@RequiredArgsConstructor
public class CameraStreamLocator {
    private final CameraLocatorMapper locators;
    private final CameraSourceMapper sources;
    private final CameraEndpointMapper endpoints;
    private final CameraCredentialMapper credentials;
    private final CameraCryptoService crypto;
    private final CameraProperties properties;
    private final StreamLocatorAdapterRegistry adapters;

    /** Stable local configuration identity, independent of expiring vendor URLs. */
    public String connectionKey(CameraStreamProfile profile) {
        return connectionKey(profile, readConfiguration(profile));
    }

    /** Scheduling needs the media grant, never the source's control credentials. */
    public record ConnectionInfo(String fingerprint, boolean forwardsCredentials) {}

    public ConnectionInfo connectionInfo(CameraStreamProfile profile) {
        var configuration = readConfiguration(profile);
        return new ConnectionInfo(
                connectionKey(profile, configuration), configuration.forwardsCredentials());
    }

    private String connectionKey(
            CameraStreamProfile profile, ConnectionConfiguration configuration) {
        var source = configuration.source();
        var snapshot = new LinkedHashMap<String, Object>();
        snapshot.put("profileId", profile.id());
        snapshot.put("sourceId", profile.sourceId());
        snapshot.put("channelId", profile.channelId());
        // Configuration edits and encrypted locator rewrites may leave playback unchanged.
        // Keep row versions and timestamps out of the media identity.
        snapshot.put("networkPolicy", source.getNetworkPolicyKey());
        snapshot.put("networkRules", properties.networkRules(source.getNetworkPolicyKey()));
        snapshot.put("kind", configuration.kind());
        snapshot.put("locator", configuration.config());
        var endpoint = configuration.endpoint();
        if (!configuration.independentAddress()) {
            snapshot.put("host", endpoint.getHost());
            snapshot.put("port", endpoint.getPort());
            snapshot.put("basePath", endpoint.getBasePath());
            snapshot.put("rtspPort", configuration.rtspPort());
        }
        snapshot.put("purpose", endpoint.getPurpose());
        snapshot.put("scheme", endpoint.getScheme());
        snapshot.put("authMode", endpoint.getAuthMode());
        snapshot.put("tlsPolicy", endpoint.getTlsPolicy());
        snapshot.put("caBundle", endpoint.getCaBundleKey());
        snapshot.put("certificate", endpoint.getCertSha256());
        var credential = configuration.credential();
        if (credential != null) {
            snapshot.put("credentialId", CameraCryptoService.credentialAad(credential));
            snapshot.put("credential", configuration.envelope());
            snapshot.put("forward", configuration.forwardsCredentials());
        }
        // Only the HMAC is retained. Neither plaintext credentials nor vendor URLs are cached.
        return crypto.sign("preview-connection", snapshot);
    }

    /** Resolve stored configuration, checking its identity when a connection was reserved. */
    public Target resolve(
            CameraStreamProfile profile,
            String expectedConnectionKey,
            Runnable authorization,
            LongSupplier deadlineNanos) {
        deadlineNanos.getAsLong();
        authorization.run();
        var configuration = readConfiguration(profile);
        // Check the same snapshot before decrypting source credentials or opening a connection.
        if (expectedConnectionKey != null
                && !expectedConnectionKey.equals(connectionKey(profile, configuration)))
            throw new CameraAdapterException("CONFIGURATION_CHANGED");
        deadlineNanos.getAsLong();
        var source = configuration.source();
        String kind = configuration.kind();
        var adapter = adapters.required(kind);
        var endpoint = configuration.endpoint();
        String username = null, password = null;
        var credential = configuration.credential();
        if (credential != null) {
            JsonNode secret =
                    crypto.decrypt(
                            CameraCryptoService.credentialAad(credential),
                            configuration.envelope());
            username = secret.path("username").asText();
            password = secret.path("password").asText();
        }
        try {
            URI control =
                    new URI(
                            endpoint.getScheme(),
                            null,
                            endpoint.getHost(),
                            endpoint.getPort(),
                            endpoint.getBasePath() == null ? "/" : endpoint.getBasePath(),
                            null,
                            null);
            var context =
                    new CameraAccessContext(
                            control,
                            source.getNetworkPolicyKey(),
                            username,
                            password,
                            configuration.rtspPort(),
                            () -> {
                                deadlineNanos.getAsLong();
                                authorization.run();
                            },
                            deadlineNanos.getAsLong());
            URI uri = adapter.resolve(kind, configuration.config(), context);
            deadlineNanos.getAsLong();
            if (uri == null
                    || !(CameraStreamProtocol.supports(kind)
                            ? CameraStreamProtocol.valueOf(kind).accepts(uri.getScheme())
                            : "rtsp".equalsIgnoreCase(uri.getScheme()))
                    || uri.getRawUserInfo() != null
                    || uri.getFragment() != null
                    || uri.getHost() == null
                    || uri.toString().length() > 8192)
                throw new CameraAdapterException("LOCATOR_INVALID");
            String userInfo = "";
            if (configuration.forwardsCredentials() && username != null && !username.isEmpty()) {
                userInfo = encode(username) + ":" + encode(password == null ? "" : password) + "@";
            }
            return new Target(kind, uri, source.getNetworkPolicyKey(), userInfo);
        } catch (CameraAdapterException ex) {
            deadlineNanos.getAsLong();
            throw ex;
        } catch (java.net.URISyntaxException | IllegalArgumentException ex) {
            throw new CameraAdapterException("LOCATOR_INVALID");
        }
    }

    private ConnectionConfiguration readConfiguration(CameraStreamProfile profile) {
        if (!profile.enabled()) throw new CameraAdapterException("PROFILE_DISABLED");
        var locator = locators.withProfile(profile.id());
        var source = sources.selectById(profile.sourceId());
        if (locator == null || source == null || !Boolean.TRUE.equals(source.getEnabled()))
            throw new CameraAdapterException("LOCATOR_NOT_CONFIGURED");
        var driver = adapters.required(locator.getLocatorKind());
        if (!driver.acceptsEndpoint(locator.getEndpointPurpose())
                || !source.getAdapterType().equals(locator.getLocatorKind())
                || !profile.sourceId().equals(locator.getSourceId()))
            throw new CameraAdapterException("LOCATOR_INVALID");
        var endpoint = endpoint(profile.sourceId(), locator);
        var credential = credential(source, endpoint);
        boolean forward =
                credential != null
                        && driver.forwardSourceCredentials()
                        && !CameraStreamProtocol.ingress(locator.getLocatorKind());
        var config = CameraLocatorConfiguration.read(crypto, locator);
        return new ConnectionConfiguration(
                locator.getLocatorKind(),
                config,
                source,
                endpoint,
                credential,
                forward,
                driver.hasIndependentAddress(config));
    }

    private record ConnectionConfiguration(
            String kind,
            JsonNode config,
            CameraSourceEntity source,
            CameraEndpointEntity endpoint,
            CameraCredentialEntity credential,
            boolean forwardsCredentials,
            boolean independentAddress) {
        int rtspPort() {
            return source.getRtspPort() == null ? 554 : source.getRtspPort();
        }

        CameraCryptoService.Envelope envelope() {
            return new CameraCryptoService.Envelope(
                    credential.getEncryptionKeyId(), credential.getSecretNonce(),
                    credential.getSecretCiphertext(), credential.getSecretTag());
        }

        @Override
        public String toString() {
            return "ConnectionConfiguration[redacted]";
        }
    }

    private CameraEndpointEntity endpoint(long sourceId, CameraLocatorEntity locator) {
        var endpoint =
                endpoints.selectOne(
                        new LambdaQueryWrapper<CameraEndpointEntity>()
                                .eq(CameraEndpointEntity::getSourceId, sourceId)
                                .eq(
                                        CameraEndpointEntity::getPurpose,
                                        locator.getEndpointPurpose()));
        if (endpoint == null) throw new CameraAdapterException("LOCATOR_NOT_CONFIGURED");
        return endpoint;
    }

    private CameraCredentialEntity credential(
            CameraSourceEntity source, CameraEndpointEntity endpoint) {
        if (endpoint.getCredentialId() == null) return null;
        var credential = credentials.selectById(endpoint.getCredentialId());
        if (credential == null || !source.getId().equals(credential.getSourceId()))
            throw new CameraAdapterException("LOCATOR_INVALID");
        return credential;
    }

    private static String encode(String value) {
        return URLEncoder.encode(value, StandardCharsets.UTF_8).replace("+", "%20");
    }

    /** In-memory only; raw vendor control credentials stay inside the locator. */
    @RequiredArgsConstructor(access = lombok.AccessLevel.PRIVATE)
    public static final class Target {
        private final String kind;
        private final URI uri;
        private final String networkPolicyKey;
        private final String userInfo;

        public String kind() {
            return kind;
        }

        public URI uri() {
            return uri;
        }

        public String networkPolicyKey() {
            return networkPolicyKey;
        }

        public String authorityAt(String pinnedAddress, int port) {
            return userInfo
                    + (pinnedAddress.contains(":") ? "[" + pinnedAddress + "]" : pinnedAddress)
                    + ":"
                    + port;
        }

        @Override
        public String toString() {
            return "Target[redacted]";
        }
    }
}
