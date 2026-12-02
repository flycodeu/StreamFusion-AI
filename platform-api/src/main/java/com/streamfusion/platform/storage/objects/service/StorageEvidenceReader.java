package com.streamfusion.platform.storage.objects.service;

import com.streamfusion.platform.common.exception.BusinessException;
import com.streamfusion.platform.common.exception.ErrorCode;
import com.streamfusion.platform.storage.configuration.service.StorageConfigurationService;
import com.streamfusion.platform.storage.objects.model.StorageObjectLocation;
import com.streamfusion.platform.storage.objects.model.StorageRange;
import com.streamfusion.platform.storage.s3.StorageHttpTransport;
import com.streamfusion.platform.storage.s3.StorageS3Client;
import java.io.InputStream;
import java.util.Map;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

/** Opens the stored object bound to a committed evidence record. The caller authorizes the read. */
@Service
@RequiredArgsConstructor
public class StorageEvidenceReader {
    private final StorageConfigurationService storage;
    private final StorageS3Client s3;

    public Content openCommitted(
            StorageObjectLocation location,
            long size,
            String contentType,
            String etag,
            String version,
            String range) {
        var instance = storage.require(location.instanceId());
        var object = s3.head(instance, location.bucket(), location.key());
        if (object.size() != size
                || !contentType.equals(object.contentType())
                || !etag.equals(object.etag())
                || version != null && !version.equals(object.objectVersionId()))
            throw BusinessException.error(ErrorCode.STORAGE_OBJECT_CHANGED);
        StorageHttpTransport.Response remote =
                s3.content(instance, location.bucket(), object, range);
        if ((range != null && !StorageRange.matches(remote.status(), remote.headers(), size, range))
                || (range == null
                        && (remote.status() != 200
                                || remote.headers().containsKey("content-range")
                                || !Long.toString(size)
                                        .equals(remote.headers().get("content-length"))))) {
            remote.close();
            throw BusinessException.error(ErrorCode.STORAGE_RANGE_INVALID);
        }
        return new Content(remote);
    }

    public static final class Content implements AutoCloseable {
        private final StorageHttpTransport.Response remote;

        private Content(StorageHttpTransport.Response remote) {
            this.remote = remote;
        }

        public int status() {
            return remote.status();
        }

        public Map<String, String> headers() {
            return remote.headers();
        }

        public InputStream body() {
            return remote.body();
        }

        @Override
        public void close() {
            remote.close();
        }
    }
}
