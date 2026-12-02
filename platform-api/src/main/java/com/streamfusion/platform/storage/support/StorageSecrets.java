package com.streamfusion.platform.storage.support;

import com.fasterxml.jackson.databind.JsonNode;
import com.streamfusion.platform.common.crypto.EnvelopeCryptoService;
import com.streamfusion.platform.storage.configuration.entity.StorageInstance;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

/** 存储实例凭据加解密与令牌签名封装，基于公共 {@link EnvelopeCryptoService} 并使用独立 AAD 与用途域。 */
@Component
@RequiredArgsConstructor
public class StorageSecrets {
    private final EnvelopeCryptoService crypto;

    public boolean ready() {
        return crypto.ready();
    }

    public JsonNode read(StorageInstance row) {
        return crypto.decrypt(
                "storage_instance/" + row.getId(),
                new EnvelopeCryptoService.Envelope(
                        row.getEncryptionKeyId(),
                        row.getSecretNonce(),
                        row.getSecretCiphertext(),
                        row.getSecretTag()));
    }

    public void save(StorageInstance row, String access, String secret) {
        var envelope =
                crypto.encrypt(
                        "storage_instance/" + row.getId(),
                        java.util.Map.of("accessKey", access, "secretKey", secret),
                        8192);
        row.setEncryptionKeyId(envelope.keyId());
        row.setSecretNonce(envelope.nonce());
        row.setSecretCiphertext(envelope.ciphertext());
        row.setSecretTag(envelope.tag());
    }

    public String fingerprint(StorageInstance row) {
        return crypto.sign(
                "storage-connection",
                java.util.Map.of(
                        "endpoint",
                        row.getEndpoint(),
                        "region",
                        row.getRegion(),
                        "policy",
                        row.getNetworkPolicyKey(),
                        "keyId",
                        row.getEncryptionKeyId(),
                        "cipher",
                        row.getSecretCiphertext()));
    }

    public String sign(Object body) {
        return crypto.sign("storage-token", body);
    }

    public boolean verify(Object body, String signature) {
        return crypto.verify("storage-token", body, signature);
    }
}
