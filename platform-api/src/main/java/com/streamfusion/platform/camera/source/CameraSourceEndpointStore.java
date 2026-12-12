package com.streamfusion.platform.camera.source;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.baomidou.mybatisplus.core.incrementer.IdentifierGenerator;
import com.streamfusion.platform.camera.driver.registry.CameraAccessAdapterRegistry;
import com.streamfusion.platform.camera.network.CameraNetworkPolicy;
import com.streamfusion.platform.camera.protocol.CameraStreamProtocol;
import com.streamfusion.platform.camera.source.dto.CameraSourceWriteDto;
import com.streamfusion.platform.camera.source.entity.CameraCredentialEntity;
import com.streamfusion.platform.camera.source.entity.CameraEndpointEntity;
import com.streamfusion.platform.camera.source.entity.CameraSourceEntity;
import com.streamfusion.platform.camera.source.mapper.CameraCredentialMapper;
import com.streamfusion.platform.camera.source.mapper.CameraEndpointMapper;
import com.streamfusion.platform.common.util.PlatformTime;
import java.time.Clock;
import java.util.Map;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

/**
 * Persists and validates source endpoints and AES-GCM encrypted credentials inside the caller's
 * source transaction.
 */
@Component
@RequiredArgsConstructor
class CameraSourceEndpointStore {
    private final CameraEndpointMapper endpoints;
    private final CameraCredentialMapper credentials;
    private final CameraNetworkPolicy rules;
    private final CameraCryptoService crypto;
    private final CameraAccessAdapterRegistry adapters;
    private final IdentifierGenerator ids;
    private final Clock clock;

    record DecryptedCredential(String username, String password) {}

    CameraCredentialEntity credential(long sourceId) {
        return credentials.selectOne(
                new LambdaQueryWrapper<CameraCredentialEntity>()
                        .eq(CameraCredentialEntity::getSourceId, sourceId));
    }

    DecryptedCredential decryptForEndpoint(long sourceId, CameraEndpointEntity endpoint) {
        var current = credential(sourceId);
        if (current == null || endpoint.getCredentialId() == null) {
            return new DecryptedCredential(null, null);
        }
        var plain =
                crypto.decrypt(
                        CameraCryptoService.credentialAad(current),
                        new CameraCryptoService.Envelope(
                                current.getEncryptionKeyId(),
                                current.getSecretNonce(),
                                current.getSecretCiphertext(),
                                current.getSecretTag()));
        return new DecryptedCredential(
                plain.path("username").asText(), plain.path("password").asText());
    }

    void deleteForSource(long sourceId) {
        endpoints.delete(
                new LambdaQueryWrapper<CameraEndpointEntity>()
                        .eq(CameraEndpointEntity::getSourceId, sourceId));
        credentials.delete(
                new LambdaQueryWrapper<CameraCredentialEntity>()
                        .eq(CameraCredentialEntity::getSourceId, sourceId));
    }

    void deleteCredential(CameraCredentialEntity credential) {
        if (credential != null) credentials.deleteById(credential.getId());
    }

    CameraCredentialEntity saveCredential(
            long sourceId,
            CameraCredentialEntity current,
            CameraSourceWriteDto.Credential command,
            boolean update,
            String purpose) {
        if (command == null
                || !purpose.equals(command.purpose())
                || command.username() == null
                || command.password() == null) throw CameraSourceRules.invalid();
        String oldUsername = null, oldPassword = null;
        if (current != null) {
            var plain =
                    crypto.decrypt(
                            CameraCryptoService.credentialAad(current),
                            new CameraCryptoService.Envelope(
                                    current.getEncryptionKeyId(),
                                    current.getSecretNonce(),
                                    current.getSecretCiphertext(),
                                    current.getSecretTag()));
            oldUsername = plain.path("username").asText();
            oldPassword = plain.path("password").asText();
        }
        if (!update
                && (!"REPLACE".equals(command.username().action())
                        || !"REPLACE".equals(command.password().action())))
            throw CameraSourceRules.invalid();
        String username = CameraSourceRules.secret(command.username(), oldUsername, 128, false);
        String password = CameraSourceRules.secret(command.password(), oldPassword, 512, false);
        boolean fresh = current == null;
        if (!fresh
                && "KEEP".equals(command.username().action())
                && "KEEP".equals(command.password().action())) return current;
        if (fresh) {
            current = new CameraCredentialEntity();
            current.setId(ids.nextId(current).longValue());
            current.setSourceId(sourceId);
            current.setPurpose(purpose);
            current.setCreatedAt(PlatformTime.now(clock));
        }
        var secret =
                crypto.encrypt(
                        CameraCryptoService.credentialAad(current),
                        Map.of("username", username, "password", password),
                        8192);
        current.setEncryptionKeyId(secret.keyId());
        current.setSecretNonce(secret.nonce());
        current.setSecretCiphertext(secret.ciphertext());
        current.setSecretTag(secret.tag());
        current.setUpdatedAt(PlatformTime.now(clock));
        if (fresh) credentials.insert(current);
        else credentials.updateById(current);
        return current;
    }

    void saveEndpoint(
            CameraSourceEntity source,
            CameraEndpointEntity current,
            CameraSourceWriteDto.Endpoint command,
            CameraCredentialEntity credential) {
        String purpose = current == null ? endpointPurpose(source, command) : current.getPurpose();
        boolean rtsp = CameraStreamProtocol.supports(source.getAdapterType());
        if (command == null
                || !purpose.equals(command.purpose())
                || !(rtsp
                        ? CameraStreamProtocol.valueOf(source.getAdapterType())
                                .accepts(command.scheme())
                        : "http".equals(command.scheme()) || "https".equals(command.scheme()))
                || !("DEVICE_HTTP".equals(purpose) ? "" : basePath(source.getAdapterType()))
                        .equals(command.basePath())
                || !"SYSTEM_CA".equals(command.tlsPolicy())) throw CameraSourceRules.invalid();
        boolean anonymous = "NONE".equals(command.authMode());
        if (CameraStreamProtocol.ingress(source.getAdapterType()) && !anonymous)
            throw CameraSourceRules.invalid();
        if (anonymous
                ? "PLATFORM".equals(source.getConnectionCategory())
                        || command.credentialPurpose() != null
                : !"DRIVER_NEGOTIATED".equals(command.authMode())
                        || !purpose.equals(command.credentialPurpose())
                        || credential == null) throw CameraSourceRules.invalid();
        CameraNetworkPolicy.port(command.port());
        String host = storedEndpointHost(source, purpose, command.host());
        boolean fresh = current == null;
        if (fresh) {
            current = new CameraEndpointEntity();
            current.setSourceId(source.getId());
            current.setPurpose(purpose);
            current.setCreatedAt(PlatformTime.now(clock));
        }
        current.setScheme(command.scheme());
        current.setHost(host);
        current.setPort(command.port());
        current.setBasePath(command.basePath());
        current.setAuthMode(command.authMode());
        current.setCredentialId(anonymous ? null : credential.getId());
        current.setTlsPolicy("SYSTEM_CA");
        current.setUpdatedAt(PlatformTime.now(clock));
        if (fresh) endpoints.insert(current);
        else
            endpoints.update(
                    null,
                    new LambdaUpdateWrapper<CameraEndpointEntity>()
                            .eq(CameraEndpointEntity::getId, current.getId())
                            .set(CameraEndpointEntity::getHost, host)
                            .set(CameraEndpointEntity::getPort, command.port())
                            .set(CameraEndpointEntity::getScheme, command.scheme())
                            .set(CameraEndpointEntity::getBasePath, command.basePath())
                            .set(CameraEndpointEntity::getAuthMode, command.authMode())
                            .set(CameraEndpointEntity::getCredentialId, current.getCredentialId())
                            .set(CameraEndpointEntity::getUpdatedAt, current.getUpdatedAt()));
    }

    String endpointPurpose(CameraSourceEntity source, CameraSourceWriteDto.Endpoint endpoint) {
        if (endpoint == null) throw CameraSourceRules.invalid();
        if ("DEVICE".equals(source.getConnectionCategory())
                && "DEVICE_HTTP".equals(endpoint.purpose())) return "DEVICE_HTTP";
        return purpose(source.getAdapterType());
    }

    String purpose(String type) {
        if (!adapters.supportsSource(type)) throw CameraSourceRules.invalid();
        return adapters.descriptor(type).endpointPurpose();
    }

    String basePath(String type) {
        if (!adapters.supportsSource(type)) throw CameraSourceRules.invalid();
        return adapters.descriptor(type).endpointPath();
    }

    String storedEndpointHost(CameraSourceEntity source, String purpose, String host) {
        return "DEVICE_HTTP".equals(purpose) || source.getNetworkPolicyKey() == null
                ? rules.storedHost(host)
                : rules.host(host, source.getNetworkPolicyKey());
    }
}
