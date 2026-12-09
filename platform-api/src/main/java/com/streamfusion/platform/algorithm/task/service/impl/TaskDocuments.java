package com.streamfusion.platform.algorithm.task.service.impl;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.streamfusion.platform.algorithm.task.pojo.dto.TaskConfigDto;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

@Component
@lombok.Getter
@lombok.experimental.Accessors(fluent = true)
@RequiredArgsConstructor
class TaskDocuments {
    final ObjectMapper json;

    String encode(Object value) {
        try {
            return json.writeValueAsString(value);
        } catch (JsonProcessingException ex) {
            throw new IllegalStateException(ex);
        }
    }

    <T> T read(String value, Class<T> type) {
        try {
            return json.readValue(value, type);
        } catch (JsonProcessingException ex) {
            throw new IllegalStateException(ex);
        }
    }

    TaskConfigDto readDraft(String value) {
        try {
            var draft = readSnapshot(value);
            requireDraftAnnotations(draft);
            return json.treeToValue(draft, TaskConfigDto.class);
        } catch (JsonProcessingException ex) {
            throw new IllegalStateException(ex);
        }
    }

    String encodeDraft(TaskConfigDto config) {
        var draft = json.valueToTree(config);
        requireDraftAnnotations(draft);
        return encode(draft);
    }

    private static void requireDraftAnnotations(JsonNode draft) {
        requireAnnotatedImage(draft.path("evidence"));
        draft.path("scenarios").forEach(scene -> requireAnnotatedImage(scene.path("evidence")));
    }

    private static void requireAnnotatedImage(JsonNode evidence) {
        if (evidence instanceof ObjectNode policy) policy.put("saveAnnotatedImage", true);
    }

    ObjectNode evidence(TaskConfigDto.Evidence config) {
        return json.<ObjectNode>valueToTree(config).put("saveAnnotatedImage", true);
    }

    JsonNode readSnapshot(String value) {
        try {
            JsonNode tree = json.readTree(value);
            if (tree instanceof ObjectNode obj) {
                normalizeResolution(obj);
            }
            return tree;
        } catch (JsonProcessingException ex) {
            throw new IllegalStateException(ex);
        }
    }

    ObjectNode readSnapshotObject(String value) {
        JsonNode node = readSnapshot(value);
        if (node instanceof ObjectNode obj) return obj;
        throw new IllegalStateException("Expected JSON object snapshot");
    }

    private static void normalizeResolution(ObjectNode obj) {
        if (!obj.has("inferenceMaxSide")) return;
        JsonNode legacy = obj.remove("inferenceMaxSide");
        if (obj.has("inferenceResolution")) return;
        if (legacy == null || !legacy.isIntegralNumber()) {
            obj.putNull("inferenceResolution");
            return;
        }
        int maxSide = Math.clamp(legacy.asInt(), 160, 7680);
        JsonNode source = obj.at("/camera/sourceResolution");
        if (!source.isObject()) source = obj.at("/camera/referenceFrame");
        if (!source.isObject()) source = obj.path("referenceFrame");
        int srcW = source.path("width").asInt(0);
        int srcH = source.path("height").asInt(0);
        int width;
        int height;
        if (srcW > 0 && srcH > 0) {
            if (srcW >= srcH) {
                width = maxSide;
                height = evenClamp((double) maxSide * srcH / srcW, 90, 4320);
            } else {
                height = Math.clamp(maxSide, 90, 4320);
                width = evenClamp((double) height * srcW / srcH, 160, 7680);
            }
        } else {
            width = maxSide;
            height = evenClamp(maxSide * 9.0 / 16.0, 90, 4320);
        }
        obj.putObject("inferenceResolution").put("width", width).put("height", height);
    }

    private static int evenClamp(double raw, int min, int max) {
        return Math.clamp((int) (Math.round(raw / 2.0) * 2), min, max);
    }

    static String digest(String value) {
        try {
            return HexFormat.of()
                    .formatHex(
                            MessageDigest.getInstance("SHA-256")
                                    .digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException(ex);
        }
    }
}
