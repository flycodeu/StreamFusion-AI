package com.streamfusion.platform.algorithm.task.service.impl;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import org.junit.jupiter.api.Test;

class TaskDocumentsTest {
    private final TaskDocuments docs =
            new TaskDocuments(new ObjectMapper().registerModule(new JavaTimeModule()));

    @Test
    void readDraftMigratesLegacyInferenceMaxSideToExplicitResolution() {
        String legacy =
                """
                {
                  "name": "旧草稿",
                  "cameraId": "1001",
                  "streamProfileId": "2001",
                  "runMode": "PRODUCTION",
                  "schedule": {"mode": "CONTINUOUS", "times": [], "shifts": [], "shutdowns": []},
                  "sampling": {"mode": "FPS", "value": 1},
                  "inferenceMaxSide": 960,
                  "previewPolicy": "ON_DEMAND",
                  "evidence": {"saveRawImage": false, "saveAnnotatedImage": false, "preRecordSeconds": 0, "postRecordSeconds": 0},
                  "defaultRegions": [],
                  "scenarios": []
                }
                """;
        var draft = docs.readDraft(legacy);
        assertThat(draft.evidence().saveAnnotatedImage()).isTrue();
        assertThat(docs.readSnapshot(legacy).at("/evidence/saveAnnotatedImage").asBoolean())
                .isFalse();
        assertThat(draft.inferenceResolution()).isNotNull();
        assertThat(draft.inferenceResolution().width()).isEqualTo(960);
        assertThat(draft.inferenceResolution().height()).isEqualTo(540);
    }

    @Test
    void readDraftPreservesNullLegacyInferenceMaxSide() {
        String legacyNull =
                """
                {
                  "name": "原画质草稿",
                  "cameraId": "1001",
                  "streamProfileId": "2001",
                  "runMode": "SHADOW",
                  "schedule": {"mode": "CONTINUOUS", "times": [], "shifts": [], "shutdowns": []},
                  "sampling": {"mode": "FPS", "value": 1},
                  "inferenceMaxSide": null,
                  "previewPolicy": "OFF",
                  "evidence": {"saveRawImage": false, "saveAnnotatedImage": false, "preRecordSeconds": 0, "postRecordSeconds": 0},
                  "defaultRegions": [],
                  "scenarios": []
                }
                """;
        var draft = docs.readDraft(legacyNull);
        assertThat(draft.inferenceResolution()).isNull();
    }

    @Test
    void readSnapshotMigratesLegacyInferenceMaxSideUsingSourceAspectRatio() {
        String snapshot =
                """
                {
                  "taskName": "旧发布快照",
                  "camera": {
                    "sourceResolution": {"width": 1280, "height": 960}
                  },
                  "inferenceMaxSide": 960
                }
                """;
        var normalized = docs.readSnapshotObject(snapshot);
        assertThat(normalized.has("inferenceMaxSide")).isFalse();
        assertThat(normalized.at("/inferenceResolution/width").asInt()).isEqualTo(960);
        assertThat(normalized.at("/inferenceResolution/height").asInt()).isEqualTo(720);
    }

    @Test
    void legacyPortraitDraftUsesReferenceFrameAndExplicitDimensionsAlwaysWin() {
        var input = docs.json().createObjectNode().put("inferenceMaxSide", 960);
        input.putObject("referenceFrame").put("width", 1080).put("height", 1920);
        var restored = docs.readSnapshotObject(input.toString());
        assertThat(restored.at("/inferenceResolution/width").asInt()).isEqualTo(540);
        assertThat(restored.at("/inferenceResolution/height").asInt()).isEqualTo(960);

        input.putObject("inferenceResolution").put("width", 960).put("height", 640);
        var explicit = docs.readSnapshotObject(input.toString());
        assertThat(explicit.get("inferenceResolution")).isEqualTo(input.get("inferenceResolution"));
        assertThat(explicit.has("inferenceMaxSide")).isFalse();
    }
}
