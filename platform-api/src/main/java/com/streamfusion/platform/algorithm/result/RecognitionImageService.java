package com.streamfusion.platform.algorithm.result;

import com.streamfusion.platform.algorithm.result.mapper.RecognitionResultMapper;
import com.streamfusion.platform.camera.scope.CameraAccessService;
import com.streamfusion.platform.camera.scope.CameraAccessService.Actor;
import com.streamfusion.platform.common.exception.BusinessException;
import com.streamfusion.platform.common.exception.ErrorCode;
import com.streamfusion.platform.storage.configuration.service.StorageConfigurationService;
import com.streamfusion.platform.storage.s3.S3Signature;
import com.streamfusion.platform.storage.s3.StorageRemoteException;
import com.streamfusion.platform.storage.s3.StorageS3Client;
import java.time.Clock;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.http.CacheControl;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Service;

@Service
@RequiredArgsConstructor
public class RecognitionImageService {
    private static final long MAX_IMAGE_BYTES = 16L * 1024 * 1024;
    private final RecognitionResultMapper mapper;
    private final CameraAccessService access;
    private final StorageConfigurationService storage;
    private final StorageS3Client s3;
    private final Clock clock;

    public ResponseEntity<byte[]> image(UUID eventId) {
        return image(eventId, access.readActor());
    }

    public ResponseEntity<byte[]> image(UUID eventId, Actor actor) {
        var row =
                mapper.image(
                        access.visibility(actor),
                        eventId.toString(),
                        ResultSearch.evidenceTimeoutCutoff(clock));
        if (row == null) throw BusinessException.error(ErrorCode.NOT_FOUND);
        if ("EXPIRED".equals(row.annotatedState()))
            return ResponseEntity.status(410).cacheControl(CacheControl.noStore()).build();
        if (!"READY".equals(row.annotatedState()))
            throw BusinessException.error(ErrorCode.NOT_FOUND);
        if (row.storageInstanceId() == null
                || row.bucket() == null
                || row.evidenceRef() == null
                || !ResultObjectKeys.isValidAnnotatedKey(row.objectKey(), row.evidenceRef())
                || row.imageSha256() == null
                || row.imageSizeBytes() == null
                || row.imageSizeBytes() < 3
                || row.imageSizeBytes() > MAX_IMAGE_BYTES)
            throw BusinessException.error(ErrorCode.STORAGE_OBJECT_CHANGED);
        var instance = storage.require(row.storageInstanceId());
        try {
            var object = s3.head(instance, row.bucket(), row.objectKey());
            if (object.size() != row.imageSizeBytes())
                throw BusinessException.error(ErrorCode.STORAGE_OBJECT_CHANGED);
            try (var remote = s3.content(instance, row.bucket(), object, null)) {
                if (remote.status() != 200)
                    throw BusinessException.error(ErrorCode.STORAGE_UPSTREAM_ERROR);
                byte[] bytes = remote.bytes(Math.toIntExact(object.size()));
                if (bytes.length != object.size()
                        || bytes[0] != (byte) 0xff
                        || bytes[1] != (byte) 0xd8
                        || bytes[2] != (byte) 0xff
                        || !row.imageSha256().equalsIgnoreCase(S3Signature.hash(bytes)))
                    throw BusinessException.error(ErrorCode.STORAGE_OBJECT_CHANGED);
                return ResponseEntity.ok()
                        .cacheControl(CacheControl.noStore())
                        .contentType(MediaType.IMAGE_JPEG)
                        .header("X-Content-Type-Options", "nosniff")
                        .body(bytes);
            }
        } catch (StorageRemoteException ex) {
            throw BusinessException.error(ErrorCode.STORAGE_UPSTREAM_ERROR);
        }
    }
}
