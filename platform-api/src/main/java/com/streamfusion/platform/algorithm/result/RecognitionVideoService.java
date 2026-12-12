package com.streamfusion.platform.algorithm.result;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.streamfusion.platform.algorithm.result.mapper.RecognitionResultMapper;
import com.streamfusion.platform.camera.scope.CameraAccessService;
import com.streamfusion.platform.common.exception.BusinessException;
import com.streamfusion.platform.common.exception.ErrorCode;
import com.streamfusion.platform.storage.objects.model.StorageRange;
import com.streamfusion.platform.storage.objects.service.StorageEvidenceReader;
import com.streamfusion.platform.storage.s3.StorageRemoteException;
import com.streamfusion.platform.system.access.service.AccessService;
import com.streamfusion.platform.system.auth.service.CurrentUserService;
import com.streamfusion.platform.system.user.pojo.enums.UserStatus;
import com.streamfusion.platform.system.user.service.UserService;
import java.io.IOException;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpRange;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Service;
import org.springframework.web.servlet.mvc.method.annotation.StreamingResponseBody;

@Service
@RequiredArgsConstructor
public class RecognitionVideoService {
    private final RecognitionResultMapper mapper;
    private final CameraAccessService cameras;
    private final UserService users;
    private final AccessService access;
    private final StorageEvidenceReader storage;
    private final ObjectMapper json;

    public ResponseEntity<StreamingResponseBody> open(UUID eventId, String range) {
        var actor = cameras.readActor();
        var raw = mapper.video(cameras.visibility(actor), eventId.toString());
        if (raw == null) throw BusinessException.error(ErrorCode.NOT_FOUND);
        var video = VideoEvidence.read(json, raw, eventId);
        if (video.report().missing()) throw BusinessException.error(ErrorCode.NOT_FOUND);
        int size = video.report().sizeBytes();
        if (range != null && !valid(range, size))
            return ResponseEntity.status(416)
                    .header(HttpHeaders.CONTENT_RANGE, "bytes */" + size)
                    .build();

        StorageEvidenceReader.Content remote;
        try {
            remote =
                    storage.openCommitted(
                            video.location(),
                            size,
                            VideoEvidence.CONTENT_TYPE,
                            video.etag(),
                            video.objectVersionId(),
                            range);
        } catch (StorageRemoteException ex) {
            throw BusinessException.error(
                    ex.status() == 412
                            ? ErrorCode.STORAGE_OBJECT_CHANGED
                            : ErrorCode.STORAGE_UPSTREAM_ERROR);
        }

        var headers = new HttpHeaders();
        headers.set(HttpHeaders.CONTENT_TYPE, VideoEvidence.CONTENT_TYPE);
        headers.set(HttpHeaders.ACCEPT_RANGES, "bytes");
        headers.set("X-Content-Type-Options", "nosniff");
        headers.setCacheControl("private, no-store");
        if (range != null)
            headers.set(HttpHeaders.CONTENT_RANGE, remote.headers().get("content-range"));
        long length = Long.parseLong(remote.headers().get("content-length"));
        headers.setContentLength(length);
        StreamingResponseBody stream =
                output -> {
                    try (remote) {
                        byte[] buffer = new byte[65536];
                        long remaining = length;
                        long nextCheck = System.nanoTime();
                        while (remaining > 0) {
                            int sizeLimit = (int) Math.min(buffer.length, remaining);
                            int count = remote.body().read(buffer, 0, sizeLimit);
                            if (count < 0) throw new IOException("Truncated alarm video");
                            if (System.nanoTime() >= nextCheck) {
                                recheck(actor.userId(), eventId, raw);
                                nextCheck = System.nanoTime() + TimeUnit.SECONDS.toNanos(2);
                            }
                            output.write(buffer, 0, count);
                            remaining -= count;
                        }
                    }
                };
        return ResponseEntity.status(remote.status()).headers(headers).body(stream);
    }

    private static boolean valid(String range, long size) {
        try {
            StorageRange.requireSyntax(range);
            var requested = HttpRange.parseRanges(range).getFirst();
            return requested.getRangeStart(size) <= requested.getRangeEnd(size);
        } catch (BusinessException | IllegalArgumentException ex) {
            return false;
        }
    }

    private void recheck(long userId, UUID eventId, String raw) throws IOException {
        var user = users.getById(userId);
        var actor = new CameraAccessService.Actor(userId, access.isSuperAdmin(userId));
        if (user == null
                || user.getStatus() != UserStatus.NORMAL.getCode()
                || CurrentUserService.requiresPasswordChange(user)
                || !access.hasModuleAccess(userId, "algorithm_result")
                || !raw.equals(mapper.video(cameras.visibility(actor), eventId.toString())))
            throw new IOException("Video access changed");
    }
}
