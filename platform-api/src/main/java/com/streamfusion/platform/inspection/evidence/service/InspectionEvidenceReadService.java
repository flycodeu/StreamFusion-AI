package com.streamfusion.platform.inspection.evidence.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.streamfusion.platform.camera.scope.CameraAccessService;
import com.streamfusion.platform.common.exception.BusinessException;
import com.streamfusion.platform.common.exception.ErrorCode;
import com.streamfusion.platform.inspection.evidence.entity.InspectionEvidence;
import com.streamfusion.platform.inspection.evidence.mapper.InspectionEvidenceMapper;
import com.streamfusion.platform.storage.objects.model.StorageObjectLocation;
import com.streamfusion.platform.storage.objects.model.StorageRange;
import com.streamfusion.platform.storage.objects.service.StorageEvidenceReader;
import com.streamfusion.platform.system.access.service.AccessService;
import com.streamfusion.platform.system.auth.service.CurrentUserService;
import com.streamfusion.platform.system.user.pojo.enums.UserStatus;
import com.streamfusion.platform.system.user.service.UserService;
import java.util.Base64;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Service;
import org.springframework.web.servlet.mvc.method.annotation.StreamingResponseBody;

/**
 * Browser evidence reads recheck camera visibility on every request and never expose storage
 * credentials.
 */
@Service
@RequiredArgsConstructor
public class InspectionEvidenceReadService {
    private final InspectionEvidenceMapper evidence;
    private final CameraAccessService cameraAccess;
    private final CurrentUserService current;
    private final UserService users;
    private final AccessService access;
    private final StorageEvidenceReader storage;

    public Map<String, Object> detail(String evidenceId) {
        var actor = cameraAccess.readActor();
        var row = committed(evidenceId);
        cameraAccess.requireVisible(row.getCameraId(), actor);
        var result = new LinkedHashMap<String, Object>();
        result.put("evidenceId", row.getEvidenceId());
        result.put("runId", row.getRunId());
        result.put("assignmentEpoch", row.getAssignmentEpoch());
        result.put("cameraId", row.getCameraId().toString());
        result.put("profileId", row.getProfileId().toString());
        result.put("kind", row.getKind());
        result.put("sizeBytes", row.getSizeBytes());
        result.put("contentType", row.getContentType());
        result.put("sha256", row.getSha256());
        result.put(
                "checksumBase64",
                Base64.getEncoder().encodeToString(HexFormat.of().parseHex(row.getSha256())));
        result.put("committedAt", row.getCommittedAt().toInstant(java.time.ZoneOffset.UTC));
        result.put("objectVersionId", row.getObjectVersionId());
        return result;
    }

    public ResponseEntity<StreamingResponseBody> content(
            String evidenceId, String disposition, String range) {
        if (!Set.of("inline", "attachment").contains(disposition))
            throw BusinessException.error(ErrorCode.VALIDATION_ERROR);
        StorageRange.requireSyntax(range);
        var actor = cameraAccess.readActor();
        var row = committed(evidenceId);
        cameraAccess.requireVisible(row.getCameraId(), actor);
        var remote =
                storage.openCommitted(
                        new StorageObjectLocation(
                                row.getInstanceId(), row.getBucket(), row.getObjectKey()),
                        row.getSizeBytes(),
                        row.getContentType(),
                        row.getEtag(),
                        row.getObjectVersionId(),
                        range);
        try {
            String type = row.getContentType().toLowerCase(Locale.ROOT);
            boolean inline =
                    disposition.equals("inline")
                            && Set.of("image/jpeg", "image/png", "video/mp4", "video/x-matroska")
                                    .contains(type);
            var headers = new HttpHeaders();
            headers.setContentType(
                    MediaType.parseMediaType(inline ? type : "application/octet-stream"));
            String suffix =
                    switch (row.getContentType()) {
                        case "image/png" -> ".png";
                        case "image/jpeg" -> ".jpg";
                        case "video/mp4" -> ".mp4";
                        default -> ".mkv";
                    };
            headers.setContentDisposition(
                    ContentDisposition.builder(inline ? "inline" : "attachment")
                            .filename(row.getEvidenceId() + suffix)
                            .build());
            headers.setCacheControl("private, no-store");
            headers.set("X-Content-Type-Options", "nosniff");
            headers.set("Accept-Ranges", "bytes");
            if (remote.headers().containsKey("content-length")) {
                long length = Long.parseLong(remote.headers().get("content-length"));
                if (length < 0 || length > row.getSizeBytes()) throw new NumberFormatException();
                headers.setContentLength(length);
            }
            if (remote.headers().containsKey("content-range"))
                headers.set("Content-Range", remote.headers().get("content-range"));
            long expectedBytes =
                    range == null
                            ? row.getSizeBytes()
                            : Long.parseLong(remote.headers().get("content-length"));
            StreamingResponseBody body =
                    output -> {
                        try (remote) {
                            byte[] buffer = new byte[65536];
                            long nextCheck = 0;
                            long streamed = 0;
                            for (int length; (length = remote.body().read(buffer)) != -1; ) {
                                streamed += length;
                                if (streamed > row.getSizeBytes())
                                    throw new java.io.IOException("Evidence exceeds indexed size");
                                if (System.nanoTime() >= nextCheck) {
                                    if (!stillVisible(
                                            actor.userId(), row.getCameraId(), row.getId()))
                                        throw new java.io.IOException("Evidence access changed");
                                    nextCheck =
                                            System.nanoTime()
                                                    + java.util.concurrent.TimeUnit.SECONDS.toNanos(
                                                            2);
                                }
                                output.write(buffer, 0, length);
                            }
                            if (streamed != expectedBytes)
                                throw new java.io.IOException(
                                        "Evidence length differs from response");
                        }
                    };
            return new ResponseEntity<>(
                    body,
                    headers,
                    org.springframework.http.HttpStatusCode.valueOf(remote.status()));
        } catch (RuntimeException ex) {
            remote.close();
            if (ex instanceof NumberFormatException)
                throw BusinessException.error(ErrorCode.STORAGE_OBJECT_CHANGED);
            throw ex;
        }
    }

    private boolean stillVisible(long userId, long cameraId, long evidenceRowId) {
        var user = users.getById(userId);
        var row = evidence.selectById(evidenceRowId);
        return user != null
                && user.getStatus() == UserStatus.NORMAL.getCode()
                && !CurrentUserService.requiresPasswordChange(user)
                && current.hasModuleAccess(userId, "camera")
                && row != null
                && "COMMITTED".equals(row.getState())
                && cameraAccess.visible(
                        cameraId,
                        new CameraAccessService.Actor(userId, access.isSuperAdmin(userId)));
    }

    private InspectionEvidence committed(String evidenceId) {
        if (evidenceId == null || !evidenceId.matches("[A-Za-z0-9][A-Za-z0-9._:-]{0,63}"))
            throw BusinessException.error(ErrorCode.NOT_FOUND);
        var row =
                evidence.selectOne(
                        new LambdaQueryWrapper<InspectionEvidence>()
                                .eq(InspectionEvidence::getEvidenceId, evidenceId)
                                .eq(InspectionEvidence::getState, "COMMITTED")
                                .orderByDesc(InspectionEvidence::getPlacementRevision)
                                .last("LIMIT 1"));
        if (row == null) throw BusinessException.error(ErrorCode.NOT_FOUND);
        return row;
    }
}
