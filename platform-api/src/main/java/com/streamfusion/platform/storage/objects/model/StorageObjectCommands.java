package com.streamfusion.platform.storage.objects.model;

public final class StorageObjectCommands {
    private StorageObjectCommands() {}

    public record Folder(
            Long instanceVersion,
            Long scopeVersion,
            String relativePrefix,
            String name,
            String idempotencyKey) {}

    public record DeleteObject(
            Long instanceVersion,
            Long scopeVersion,
            String key,
            String objectToken,
            String idempotencyKey) {
        @Override
        public String toString() {
            return "StorageDeleteObject[redacted]";
        }
    }

    public record FolderDeletion(
            Long instanceVersion, Long scopeVersion, String prefix, String idempotencyKey) {}
}
