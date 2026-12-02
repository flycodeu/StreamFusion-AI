package com.streamfusion.platform.storage.objects.service;

import com.streamfusion.platform.common.exception.BusinessException;
import com.streamfusion.platform.common.exception.ErrorCode;
import com.streamfusion.platform.storage.configuration.entity.StorageInstance;
import com.streamfusion.platform.storage.configuration.service.StorageConfigurationService;
import com.streamfusion.platform.storage.objects.model.StorageObjectLocation;
import com.streamfusion.platform.storage.s3.StorageNetwork;
import com.streamfusion.platform.storage.s3.StorageS3Client;
import java.io.InputStream;
import java.net.URI;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.Base64;
import java.util.HexFormat;
import java.util.Map;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

/** Writes and verifies evidence at the location selected by the reservation. */
@Service
@RequiredArgsConstructor
public class StorageEvidenceWriter {
    private final StorageConfigurationService storage;
    private final StorageNetwork network;
    private final StorageS3Client s3;

    public record VerifiedObject(String etag, String objectVersionId) {}

    public record PutGrant(String url, Map<String, String> headers, String checksumBase64) {
        @Override
        public String toString() {
            return "PutGrant[redacted]";
        }
    }

    public PutGrant grant(
            StorageObjectLocation location,
            long endpointRevision,
            long size,
            String contentType,
            String sha256,
            int seconds,
            Instant now) {
        var instance = storage.require(location.instanceId());
        if (!Boolean.TRUE.equals(instance.getWriteEnabled())
                || instance.getVersion() + 1 != endpointRevision)
            throw BusinessException.error(ErrorCode.DEPENDENCY_UNAVAILABLE)
                    .diagnosed("EVIDENCE_STORE_NOT_WRITABLE");
        network.validateEndpoint(URI.create(instance.getEndpoint()));
        String checksumBase64 = Base64.getEncoder().encodeToString(HexFormat.of().parseHex(sha256));
        var grant =
                s3.presignedPut(
                        instance,
                        location.bucket(),
                        location.key(),
                        size,
                        contentType,
                        checksumBase64,
                        seconds,
                        now);
        return new PutGrant(grant.url(), grant.headers(), checksumBase64);
    }

    public VerifiedObject verify(
            StorageObjectLocation location,
            long size,
            String contentType,
            String etag,
            String version,
            String sha256,
            long maximumBytes) {
        var instance = storage.require(location.instanceId());
        var object = s3.head(instance, location.bucket(), location.key());
        if (object.size() != size
                || !contentType.equals(object.contentType())
                || etag != null && !etag.equals(object.etag())
                || version != null && !version.equals(object.objectVersionId())
                || !sameBytes(instance, location.bucket(), object, size, sha256, maximumBytes))
            return null;
        return new VerifiedObject(object.etag(), object.objectVersionId());
    }

    private boolean sameBytes(
            StorageInstance instance,
            String bucket,
            StorageS3Client.ObjectInfo object,
            long size,
            String sha256,
            long maximumBytes) {
        try (var response = s3.content(instance, bucket, object, null)) {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            InputStream stream = response.body();
            byte[] buffer = new byte[65536];
            long count = 0;
            for (int n; (n = stream.read(buffer)) != -1; ) {
                count += n;
                if (count > maximumBytes || count > size) return false;
                digest.update(buffer, 0, n);
            }
            return count == size
                    && MessageDigest.isEqual(digest.digest(), HexFormat.of().parseHex(sha256));
        } catch (Exception ex) {
            return false;
        }
    }
}
