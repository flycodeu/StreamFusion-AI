package com.streamfusion.platform.camera.source;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.streamfusion.platform.camera.config.CameraProperties;
import com.streamfusion.platform.camera.source.entity.CameraCredentialEntity;
import com.streamfusion.platform.common.crypto.EnvelopeCryptoService;
import java.util.List;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

/** 相机模块凭据加解密门面，底层委托 {@link EnvelopeCryptoService} 并封装相机凭据 AAD 规则。 */
@Service
public class CameraCryptoService {
    private final EnvelopeCryptoService crypto;

    @Autowired
    public CameraCryptoService(EnvelopeCryptoService crypto) {
        this.crypto = crypto;
    }

    public CameraCryptoService(CameraProperties properties, ObjectMapper json) {
        this(new EnvelopeCryptoService(properties, json));
    }

    public boolean ready() {
        return crypto.ready();
    }

    public String activeKeyId() {
        return crypto.activeKeyId();
    }

    public List<String> keyIds() {
        return crypto.keyIds();
    }

    public String canonical(Object value) {
        return crypto.canonical(value);
    }

    public byte[] digest(String keyId, String purpose, Object value) {
        return crypto.digest(keyId, purpose, value);
    }

    public String sign(String purpose, Object value) {
        return crypto.sign(purpose, value);
    }

    public boolean verify(String purpose, Object value, String signature) {
        return crypto.verify(purpose, value, signature);
    }

    public Envelope encrypt(String aad, Object value, int maxBytes) {
        var envelope = crypto.encrypt(aad, value, maxBytes);
        return new Envelope(
                envelope.keyId(), envelope.nonce(), envelope.ciphertext(), envelope.tag());
    }

    public JsonNode toNode(Object value) {
        return crypto.toNode(value);
    }

    public JsonNode decrypt(String aad, Envelope envelope) {
        return crypto.decrypt(
                aad,
                new EnvelopeCryptoService.Envelope(
                        envelope.keyId(), envelope.nonce(), envelope.ciphertext(), envelope.tag()));
    }

    public record Envelope(String keyId, byte[] nonce, byte[] ciphertext, byte[] tag) {
        @Override
        public String toString() {
            return "Envelope[redacted]";
        }
    }

    public static String credentialAad(CameraCredentialEntity c) {
        return "camera_source_credential/"
                + c.getSourceId()
                + "/"
                + c.getId()
                + "/"
                + c.getPurpose();
    }
}
