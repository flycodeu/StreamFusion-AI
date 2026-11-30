package com.streamfusion.platform.media.preview;

import com.fasterxml.jackson.annotation.JsonAnySetter;
import com.streamfusion.platform.camera.pojo.vo.CameraGroupVo;
import com.streamfusion.platform.common.exception.BusinessException;
import com.streamfusion.platform.common.exception.ErrorCode;
import com.streamfusion.platform.common.pojo.dto.PageQueryDto;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import lombok.Getter;
import lombok.Setter;

/** Public preview contracts contain metadata and short-lived identifiers, never source locators. */
public final class PreviewModels {
    private PreviewModels() {}

    @Getter
    @Setter
    public static class CatalogQuery extends PageQueryDto {
        private String name;
    }

    public record Profile(
            String streamProfileId,
            String label,
            String usage,
            boolean enabled,
            boolean configured,
            String videoCodec,
            Integer width,
            Integer height,
            BigDecimal frameRate,
            Long bitrateKbps) {}

    public record Device(String deviceId, String name, long channelCount, List<String> groupIds) {}

    public record DevicePage(
            List<Device> items, int page, int size, long total, List<CameraGroupVo> groups) {}

    public record Channel(
            String channelId,
            String name,
            String deviceId,
            String deviceName,
            String defaultPreviewProfileId,
            List<Profile> profiles) {}

    public record CreateLease(
            String clientRequestId,
            String channelId,
            String streamProfileId,
            String usage,
            List<String> videoCodecs) {
        @JsonAnySetter
        void rejectUnknown(String field, Object value) {
            throw BusinessException.error(ErrorCode.VALIDATION_ERROR);
        }
    }

    public record Capacity(
            int maxSessions,
            int occupiedSessions,
            int closingSessions,
            int maxTranscodes,
            Integer occupiedTranscodes,
            boolean transcodesAvailable,
            Instant observedAt) {}

    public record LeaseView(
            String leaseId,
            String cameraId,
            String streamProfileId,
            String state,
            String reasonCode,
            Instant expiresAt,
            String videoCodec,
            boolean transcoded) {
        public static LeaseView unavailable(String camera, String profile, String reason) {
            return new LeaseView(null, camera, profile, "UNAVAILABLE", reason, null, null, false);
        }
    }

    public record Offer(String sdp) {
        @Override
        public String toString() {
            return "Offer[redacted]";
        }
    }

    public record Answer(String sdp, String type) {
        @Override
        public String toString() {
            return "Answer[redacted]";
        }
    }

    public record Stats(
            String state,
            String videoCodec,
            Integer width,
            Integer height,
            Double frameRate,
            Double mediaKbps,
            Integer readers,
            Instant observedAt) {}
}
