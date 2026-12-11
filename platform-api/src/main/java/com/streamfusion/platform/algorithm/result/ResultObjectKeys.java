package com.streamfusion.platform.algorithm.result;

import java.nio.charset.StandardCharsets;
import java.util.UUID;
import java.util.regex.Pattern;

/** Validates S3 object keys for recognition annotated images while keeping legacy keys readable. */
public final class ResultObjectKeys {
    private static final Pattern UUID_PATTERN =
            Pattern.compile("^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$");
    private static final Pattern DATE_FOLDER_PATTERN = Pattern.compile("^\\d{4}-\\d{2}-\\d{2}$");

    private ResultObjectKeys() {}

    public static String legacyAnnotatedKey(UUID evidenceId) {
        return "annotated/" + evidenceId + ".jpg";
    }

    public static boolean isValidAnnotatedKey(String objectKey, String evidenceRef) {
        if (objectKey == null || evidenceRef == null) return false;
        if (!UUID_PATTERN.matcher(evidenceRef).matches()) return false;
        if (objectKey.length() > 512
                || objectKey.getBytes(StandardCharsets.UTF_8).length > 1024
                || !objectKey.startsWith("annotated/")
                || !objectKey.endsWith(".jpg")
                || objectKey.indexOf('\\') >= 0
                || objectKey.indexOf('%') >= 0
                || objectKey.indexOf('?') >= 0
                || objectKey.indexOf('#') >= 0
                || objectKey.codePoints().anyMatch(Character::isISOControl)) return false;
        String[] parts = objectKey.split("/", -1);
        for (String part : parts) {
            if (part.isEmpty() || ".".equals(part) || "..".equals(part)) return false;
        }
        if (parts.length == 2) {
            return ("annotated/" + evidenceRef + ".jpg").equals(objectKey);
        }
        if (parts.length == 4) {
            if (!DATE_FOLDER_PATTERN.matcher(parts[2]).matches()) return false;
            String file = parts[3];
            return file.endsWith("_" + evidenceRef.substring(0, 8) + ".jpg")
                    || file.endsWith("_" + evidenceRef + ".jpg");
        }
        if (parts.length == 5) {
            if (!DATE_FOLDER_PATTERN.matcher(parts[3]).matches()) return false;
            String file = parts[4];
            return file.endsWith("_" + evidenceRef.substring(0, 8) + ".jpg")
                    || file.endsWith("_" + evidenceRef + ".jpg");
        }
        return false;
    }
}
