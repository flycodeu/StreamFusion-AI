package com.streamfusion.platform.camera.access.model;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Typed asset receipts inside the import pipeline; the API exposes IDs as decimal strings. */
public record CameraImportResult(
        long sourceId,
        long sourceVersion,
        List<ImportedCamera> cameras,
        int createdCount,
        int existingCount,
        int createdDeviceCount,
        int reusedDeviceCount) {
    public CameraImportResult {
        cameras = List.copyOf(cameras);
    }

    public enum Status {
        CREATED,
        EXISTING
    }

    public record ImportedCamera(
            int candidateIndex, Long deviceId, long cameraId, long version, Status status) {
        private Map<String, Object> toView() {
            Map<String, Object> view = new LinkedHashMap<>();
            view.put("candidateId", "c" + candidateIndex);
            view.put("deviceId", deviceId == null ? null : deviceId.toString());
            view.put("channelId", Long.toString(cameraId));
            view.put("cameraId", Long.toString(cameraId));
            view.put("version", Long.toString(version));
            view.put("status", status.name());
            return view;
        }
    }

    public Map<String, Object> toView() {
        return Map.of(
                "sourceId", Long.toString(sourceId),
                "sourceVersion", Long.toString(sourceVersion),
                "cameras", cameras.stream().map(ImportedCamera::toView).toList(),
                "createdCount", createdCount,
                "existingCount", existingCount,
                "createdDeviceCount", createdDeviceCount,
                "reusedDeviceCount", reusedDeviceCount,
                "selectedChannelCount", cameras.size(),
                "createdChannelCount", createdCount);
    }
}
