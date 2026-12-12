package com.streamfusion.platform.camera.device.service;

import com.streamfusion.platform.audit.pojo.dto.AuditContextDto;
import com.streamfusion.platform.audit.service.AuditService;
import com.streamfusion.platform.camera.device.entity.CameraChannelEntity;
import com.streamfusion.platform.camera.device.entity.CameraDeviceEntity;
import com.streamfusion.platform.camera.scope.CameraAccessService.Actor;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

/** Asset change summaries recorded in the calling write transaction. */
@Component
@RequiredArgsConstructor
class CameraAssetAudit {
    private final AuditService audit;

    void deviceCreated(Actor actor, long id, String name, AuditContextDto context) {
        named(actor, "CAMERA_DEVICE", id, "CAMERA_DEVICE_CREATE", name, context);
    }

    void deviceUpdated(
            Actor actor,
            CameraDeviceEntity before,
            String name,
            long version,
            AuditContextDto context) {
        var changes = new LinkedHashMap<String, Object>();
        changes.put("name", name);
        changes.put("beforeVersion", before.getVersion().toString());
        changes.put("afterVersion", Long.toString(version));
        audit.record(
                actor.userId(),
                "CAMERA_DEVICE",
                before.getId(),
                "CAMERA_DEVICE_UPDATE",
                "SUCCESS",
                null,
                context,
                changes);
    }

    void deviceDeleted(Actor actor, CameraDeviceEntity device, AuditContextDto context) {
        named(
                actor,
                "CAMERA_DEVICE",
                device.getId(),
                "CAMERA_DEVICE_DELETE",
                device.getSourceName(),
                context);
    }

    void channelCreated(Actor actor, CameraChannelEntity channel, AuditContextDto context) {
        named(actor, "CAMERA", channel.getId(), "CAMERA_CREATE", channel.getName(), context);
    }

    void channelDeleted(Actor actor, CameraChannelEntity channel, AuditContextDto context) {
        named(actor, "CAMERA", channel.getId(), "CAMERA_DELETE", channel.getName(), context);
    }

    void channelUpdated(
            Actor actor,
            CameraChannelEntity before,
            String name,
            String lifecycle,
            Long defaultId,
            boolean recording,
            long nextVersion,
            AuditContextDto context) {
        Map<String, Object> summary = new LinkedHashMap<>();
        summary.put("name", name);
        summary.put("beforeLifecycle", before.getLifecycle());
        summary.put(
                "beforeRecordingAllowed",
                Boolean.toString(Boolean.TRUE.equals(before.getRecordingAllowed())));
        summary.put("afterRecordingAllowed", Boolean.toString(recording));
        summary.put("afterLifecycle", lifecycle);
        summary.put(
                "beforeDefaultProfileId",
                Objects.toString(before.getDefaultPreviewProfileId(), null));
        summary.put("afterDefaultProfileId", Objects.toString(defaultId, null));
        summary.put("beforeVersion", before.getVersion().toString());
        summary.put("afterVersion", Long.toString(nextVersion));
        audit.record(
                actor.userId(),
                "CAMERA",
                before.getId(),
                "CAMERA_UPDATE",
                "SUCCESS",
                null,
                context,
                summary);
    }

    private void named(
            Actor actor,
            String type,
            long id,
            String action,
            String name,
            AuditContextDto context) {
        var changes = new LinkedHashMap<String, Object>();
        changes.put("name", name);
        audit.record(actor.userId(), type, id, action, "SUCCESS", null, context, changes);
    }
}
