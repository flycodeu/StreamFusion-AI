package com.streamfusion.platform.algorithm.task.service.impl;

import com.streamfusion.platform.algorithm.result.ResultObjectKeys;
import com.streamfusion.platform.algorithm.task.mapper.ResultRevisionMapper;
import com.streamfusion.platform.algorithm.task.pojo.dto.ResultBatch.Item;
import com.streamfusion.platform.common.exception.BusinessException;
import com.streamfusion.platform.storage.configuration.service.StorageConfigurationService;
import com.streamfusion.platform.storage.s3.StorageRemoteException;
import com.streamfusion.platform.storage.s3.StorageS3Client;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

/** Performs remote I/O before opening the short database transaction for a new image revision. */
@Service
@RequiredArgsConstructor
public class ResultImageAvailability {
    private final ResultRevisionMapper revisions;
    private final ResultMediaLocations locations;
    private final StorageConfigurationService storage;
    private final StorageS3Client s3;

    public record Checked(long instanceId, String bucket, String key) {}

    public Checked check(String node, UUID instance, Item item) {
        var image = item.evidence().annotated();
        if (!"READY".equals(image.state()) || revisions.registered(node, instance.toString()) != 1)
            return null;
        var row =
                revisions.pendingImage(
                        item.eventId().toString(),
                        node,
                        image.evidenceId().toString(),
                        item.revision() - 1,
                        item.revision() == 3 ? "MISSING" : "PENDING");
        if (row == null) return null;
        var location =
                row.storageInstanceId() == null
                        ? locations.nodes().get(node)
                        : new ResultMediaLocations.Location(row.storageInstanceId(), row.bucket());
        if (location == null) return null;
        if (image.objectKey() != null
                && row.objectKey() != null
                && !row.objectKey().equals(image.objectKey())) return null;
        String key =
                image.objectKey() != null
                        ? image.objectKey()
                        : row.objectKey() != null
                                ? row.objectKey()
                                : ResultObjectKeys.legacyAnnotatedKey(image.evidenceId());
        if (!ResultObjectKeys.isValidAnnotatedKey(key, image.evidenceId().toString())) return null;
        try {
            var object = s3.head(storage.require(location.instanceId()), location.bucket(), key);
            if (object.size() != image.sizeBytes()
                    || !"image/jpeg".equalsIgnoreCase(object.contentType())) return null;
            return new Checked(location.instanceId(), location.bucket(), key);
        } catch (BusinessException | StorageRemoteException e) {
            return null;
        }
    }
}
