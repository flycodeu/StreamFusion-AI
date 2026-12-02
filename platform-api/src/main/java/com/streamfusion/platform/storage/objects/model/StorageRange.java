package com.streamfusion.platform.storage.objects.model;

import com.streamfusion.platform.common.exception.BusinessException;
import com.streamfusion.platform.common.exception.ErrorCode;
import java.util.Map;
import java.util.regex.Pattern;

public final class StorageRange {
    private static final Pattern CONTENT_RANGE =
            Pattern.compile("bytes ([0-9]+)-([0-9]+)/([0-9]+)");

    private StorageRange() {}

    public static void requireSyntax(String range) {
        if (range != null
                && (!range.matches("bytes=(?:[0-9]+-[0-9]*|-[0-9]+)") || range.length() > 80))
            throw BusinessException.error(ErrorCode.STORAGE_RANGE_INVALID);
    }

    public static boolean matches(
            int status, Map<String, String> headers, long totalSize, String requested) {
        if (status != 206) return false;
        String header = headers.get("content-range");
        if (header == null) return false;
        var matched = CONTENT_RANGE.matcher(header);
        if (!matched.matches()) return false;
        try {
            long start = Long.parseLong(matched.group(1));
            long end = Long.parseLong(matched.group(2));
            long total = Long.parseLong(matched.group(3));
            String[] parts = requested.substring(6).split("-", -1);
            long wantedStart;
            long wantedEnd;
            if (parts[0].isEmpty()) {
                long suffix = Long.parseLong(parts[1]);
                if (suffix < 1) return false;
                wantedStart = Math.max(0, totalSize - suffix);
                wantedEnd = totalSize - 1;
            } else {
                wantedStart = Long.parseLong(parts[0]);
                wantedEnd =
                        parts[1].isEmpty()
                                ? totalSize - 1
                                : Math.min(totalSize - 1, Long.parseLong(parts[1]));
            }
            String contentLength = headers.get("content-length");
            if (contentLength == null) return false;
            return total == totalSize
                    && start == wantedStart
                    && end == wantedEnd
                    && start <= end
                    && Long.parseLong(contentLength) == end - start + 1;
        } catch (NumberFormatException ex) {
            return false;
        }
    }
}
