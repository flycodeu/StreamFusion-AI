package com.streamfusion.platform.algorithm.result;

import com.fasterxml.jackson.annotation.JsonIgnore;
import com.fasterxml.jackson.databind.JsonNode;
import java.math.BigDecimal;
import java.time.LocalDateTime;
import lombok.Getter;
import lombok.Setter;

@Getter
@Setter
public class RecognitionResult {
    private String eventId;
    private String taskId;
    private String cameraId;
    private String taskName;
    private String cameraName;
    private String scenarioName;
    private String scenarioCode;
    private String reasonCode;
    private String resultKind;
    private BigDecimal confidence;
    private String sourceNodeId;
    private String sourceNodeName;
    private String runMode;
    private LocalDateTime observedAt;
    private LocalDateTime receivedAt;
    private String annotatedState;

    public String getAnnotatedImageUrl() {
        return "READY".equals(annotatedState)
                ? "/api/algorithm/events/" + eventId + "/images/annotated"
                : null;
    }

    @Getter
    @Setter
    public static class Detail extends RecognitionResult {
        private String taskVersion;
        private String assignmentId;
        private String assignmentEpoch;
        private String bindingId;
        private String runId;
        private String sourceInstanceId;
        private String subjectKey;
        private String modelCode;
        private String modelSha256;
        private Integer sourceWidth;
        private Integer sourceHeight;
        private Integer totalBoxCount;
        private JsonNode boxes;
        private JsonNode output;
        private JsonNode groupPath;
        private VideoEvidence.View video;
        @JsonIgnore private String videoJson;
        @JsonIgnore private String boxesJson;
        @JsonIgnore private String outputJson;
        @JsonIgnore private String groupPathJson;
        private Integer lastRevision;
        private String evidenceRef;
        private String imageErrorCode;
        private String timeSource;
    }
}
