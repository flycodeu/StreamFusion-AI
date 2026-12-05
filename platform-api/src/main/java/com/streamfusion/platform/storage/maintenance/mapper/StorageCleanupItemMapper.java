package com.streamfusion.platform.storage.maintenance.mapper;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.streamfusion.platform.common.util.PlatformTime;
import com.streamfusion.platform.storage.maintenance.entity.StorageCleanupItem;
import com.streamfusion.platform.storage.s3.StorageS3Client;
import java.time.LocalDateTime;
import java.util.Collection;
import org.apache.ibatis.annotations.Mapper;

@Mapper
public interface StorageCleanupItemMapper extends BaseMapper<StorageCleanupItem> {
    default void replaceCandidates(
            long planId, Collection<StorageS3Client.ObjectInfo> objects, String reason) {
        delete(
                new LambdaQueryWrapper<StorageCleanupItem>()
                        .eq(StorageCleanupItem::getPlanId, planId));
        if (objects.isEmpty()) return;
        var rows =
                objects.stream()
                        .map(
                                object -> {
                                    var row = new StorageCleanupItem();
                                    row.setPlanId(planId);
                                    row.setObjectKey(object.key());
                                    row.setEtag(object.etag());
                                    row.setSizeBytes(object.size());
                                    row.setLastModified(
                                            LocalDateTime.ofInstant(
                                                    object.lastModified(), PlatformTime.ZONE));
                                    row.setStatus("NOT_SENT");
                                    row.setReasonCode(reason);
                                    return row;
                                })
                        .toList();
        insert(rows, 200);
    }
}
