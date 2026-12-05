package com.streamfusion.platform.storage.objects.service;

import com.streamfusion.platform.common.util.PlatformTime;
import com.streamfusion.platform.storage.configuration.entity.StorageInstance;
import com.streamfusion.platform.storage.configuration.entity.StorageScope;
import com.streamfusion.platform.storage.maintenance.entity.StorageCleanupItem;
import com.streamfusion.platform.storage.maintenance.mapper.StorageCleanupItemMapper;
import com.streamfusion.platform.storage.s3.StorageRemoteException;
import com.streamfusion.platform.storage.s3.StorageS3Client;
import com.streamfusion.platform.storage.tasks.entity.StorageTask;
import com.streamfusion.platform.storage.tasks.service.StorageTaskService;
import java.time.Duration;
import java.util.ArrayDeque;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

/**
 * S3 folder protection checks, bounded recursive snapshot scanning (including SeaweedFS empty
 * directory markers), and content-conditional item deletion.
 */
@Component
@RequiredArgsConstructor
class StorageFolderSnapshotScanner {
    private static final int MAX_OBJECTS = 5000;

    private final StorageTaskService tasks;
    private final StorageCleanupItemMapper items;
    private final StorageS3Client s3;

    void requireSupportedProtection(StorageInstance instance, StorageScope scope) {
        var state = s3.protection(instance, scope.getBucket());
        // Manual deletion is content-conditional. Version history and retention are outside this
        // action.
        if (state.versioning()
                || state.objectLock()
                || !"STORAGE_DELETE_IDENTITY_UNVERIFIED".equals(state.reason()))
            throw new StorageRemoteException("STORAGE_FOLDER_PROTECTION_UNSUPPORTED", 409);
    }

    Map<String, StorageS3Client.ObjectInfo> snapshot(
            StorageTask task, StorageInstance instance, StorageScope scope, String prefix) {
        long deadline = System.nanoTime() + Duration.ofMinutes(2).toNanos();
        var result = new TreeMap<String, StorageS3Client.ObjectInfo>();
        String cursor = null;
        var seen = new HashSet<String>();
        do {
            tasks.validate(task);
            if (System.nanoTime() > deadline)
                throw new StorageRemoteException("STORAGE_FOLDER_SCAN_LIMIT", 409);
            var page = s3.list(instance, scope.getBucket(), prefix, cursor, 500, false);
            for (var object : page.items()) {
                if (object.etag() == null
                        || object.etag().isBlank()
                        || result.putIfAbsent(object.key(), object) != null)
                    throw new StorageRemoteException("STORAGE_FOLDER_CHANGED", 409);
                if (result.size() > MAX_OBJECTS)
                    throw new StorageRemoteException("STORAGE_FOLDER_SCAN_LIMIT", 409);
            }
            cursor = page.nextCursor();
            if (cursor != null && !seen.add(cursor))
                throw new StorageRemoteException("STORAGE_CURSOR_INVALID", 409);
        } while (cursor != null);
        // SeaweedFS can expose unmarked empty directories only through CommonPrefixes. A flat
        // object listing omits them, so include their current HEAD identity in this same snapshot.
        var pending = new ArrayDeque<String>();
        var directories = new HashSet<String>();
        pending.add(prefix);
        directories.add(prefix);
        while (!pending.isEmpty()) {
            String directory = pending.removeFirst();
            tasks.validate(task);
            if (System.nanoTime() > deadline)
                throw new StorageRemoteException("STORAGE_FOLDER_SCAN_LIMIT", 409);
            try {
                var marker = s3.head(instance, scope.getBucket(), directory);
                if (marker.size() != 0 || marker.etag() == null || marker.etag().isBlank())
                    throw new StorageRemoteException("STORAGE_FOLDER_CHANGED", 409);
                result.putIfAbsent(directory, marker);
                if (result.size() > MAX_OBJECTS)
                    throw new StorageRemoteException("STORAGE_FOLDER_SCAN_LIMIT", 409);
            } catch (StorageRemoteException absent) {
                // Generic S3 prefixes may have children without a HEAD-able directory object.
                if (absent.status() != 404) throw absent;
            }
            cursor = null;
            seen.clear();
            do {
                tasks.validate(task);
                if (System.nanoTime() > deadline)
                    throw new StorageRemoteException("STORAGE_FOLDER_SCAN_LIMIT", 409);
                var page = s3.list(instance, scope.getBucket(), directory, cursor, 500, true);
                for (String child : page.commonPrefixes()) {
                    if (!child.startsWith(directory)
                            || child.equals(directory)
                            || !child.endsWith("/"))
                        throw new StorageRemoteException("STORAGE_RESPONSE_INVALID", 200);
                    if (directories.add(child)) pending.addLast(child);
                    if (directories.size() > MAX_OBJECTS)
                        throw new StorageRemoteException("STORAGE_FOLDER_SCAN_LIMIT", 409);
                }
                cursor = page.nextCursor();
                if (cursor != null && !seen.add(cursor))
                    throw new StorageRemoteException("STORAGE_CURSOR_INVALID", 409);
            } while (cursor != null);
        }
        return result;
    }

    int deleteCandidates(
            StorageTask task,
            StorageInstance instance,
            StorageScope scope,
            String folderPrefix,
            List<StorageCleanupItem> candidates) {
        long deadline = System.nanoTime() + Duration.ofMinutes(10).toNanos();
        int deleted = 0;
        for (var row : candidates) {
            tasks.validate(task);
            if (System.nanoTime() > deadline)
                throw new StorageRemoteException("STORAGE_FOLDER_DELETE_LIMIT", 409);
            boolean marker = row.getObjectKey().endsWith("/");
            StorageS3Client.ObjectInfo object;
            try {
                object = s3.head(instance, scope.getBucket(), row.getObjectKey());
            } catch (StorageRemoteException ex) {
                // SeaweedFS may remove an empty parent automatically after deleting its final
                // child.
                if (marker && ex.status() == 404) {
                    recordStatus(task, row, "ABSENT", null);
                    continue;
                }
                throw ex;
            }
            if (!same(row, object, !marker))
                throw new StorageRemoteException("STORAGE_FOLDER_CHANGED", 409);
            tasks.checkpoint(
                    task,
                    "DELETING",
                    Map.of("deleted", deleted, "total", candidates.size(), "prefix", folderPrefix),
                    null);
            recordStatus(task, row, "SENDING", null);
            try {
                if (marker) s3.deleteEmptyMarker(instance, scope.getBucket(), object);
                else s3.deleteSelected(instance, scope.getBucket(), object);
            } catch (StorageRemoteException failure) {
                if (failure.status() != 0) {
                    recordStatus(task, row, "FAILED", failure.reason());
                }
                throw failure;
            }
            recordStatus(task, row, "DELETED", null);
            deleted++;
        }
        return deleted;
    }

    private void recordStatus(
            StorageTask task, StorageCleanupItem row, String status, String reason) {
        tasks.writeWhileOwned(
                task,
                () -> {
                    row.setStatus(status);
                    row.setReasonCode(reason);
                    items.updateById(row);
                });
    }

    boolean isFolderEmpty(StorageInstance instance, StorageScope scope, String folderPrefix) {
        var remaining = s3.list(instance, scope.getBucket(), folderPrefix, null, 1, false);
        var remainingDirectories =
                s3.list(instance, scope.getBucket(), folderPrefix, null, 1, true);
        boolean directoryAbsent = false;
        try {
            s3.head(instance, scope.getBucket(), folderPrefix);
        } catch (StorageRemoteException absent) {
            if (absent.status() != 404) throw absent;
            directoryAbsent = true;
        }
        return directoryAbsent
                && remaining.items().isEmpty()
                && !remaining.hasMore()
                && remainingDirectories.items().isEmpty()
                && remainingDirectories.commonPrefixes().isEmpty()
                && !remainingDirectories.hasMore();
    }

    boolean same(StorageCleanupItem row, StorageS3Client.ObjectInfo object, boolean modified) {
        return object != null
                && row.getEtag().equals(object.etag())
                && row.getSizeBytes() == object.size()
                && (!modified
                        || row.getLastModified()
                                .atZone(PlatformTime.ZONE)
                                .toInstant()
                                .equals(object.lastModified()));
    }
}
