package com.streamfusion.platform.common.logging;

import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;

/**
 * Single source of truth for log secret redaction, sensitive key classification, and safe HTTP
 * query-string formatting.
 */
public final class LogRedactor {
    private static final Pattern URL = Pattern.compile("(?i)([a-z][a-z0-9+.-]*://)[^/\\s@]+@");
    private static final Pattern BEARER = Pattern.compile("(?i)\\bBearer\\s+[^\\s,;\"']+");
    private static final Pattern PASSWORD_HASH =
            Pattern.compile(
                    "\\$2[aby]\\$\\d{2}\\$[./A-Za-z0-9]{53}|\\$argon2(?:id|i|d)(?:\\$v=\\d+)?\\$m=\\d+,t=\\d+,p=\\d+(?:\\$[A-Za-z0-9+/=_-]+){1,2}");
    private static final Pattern SECRET =
            Pattern.compile(
                    "(?i)[\"']?(?:captcha[_-]?answer|(?:password|passwd|token|secret)(?:[_-]?(?:hash|ciphertext|nonce|tag|key|value))?|api[_-]?key|access[_-]?key|access[_-]?token|authorization)[\"']?\\s*[:=]\\s*");

    private static final List<String> SENSITIVE_KEY_TOKENS =
            List.of(
                    "password",
                    "passwd",
                    "hash",
                    "secret",
                    "token",
                    "credential",
                    "apikey",
                    "api_key",
                    "accesskey",
                    "access_key",
                    "secretkey",
                    "secret_key",
                    "authorization",
                    "captcha",
                    "passphrase",
                    "ciphertext",
                    "nonce");

    private static final List<String> SAFE_ID_SUFFIXES = List.of("id", "ids", "keyid", "version");

    private LogRedactor() {}

    public static String redact(String value) {
        // Redact quoted values before transport substitutions can remove an escape character.
        String result = redactSecrets(value, true);
        result = URL.matcher(result).replaceAll("$1[REDACTED]@");
        result = BEARER.matcher(result).replaceAll("Bearer [REDACTED]");
        result = PASSWORD_HASH.matcher(result).replaceAll("[REDACTED]");
        result = redactSecrets(result, false);
        return result.substring(0, Math.min(result.length(), 16384));
    }

    public static boolean isSensitiveKey(String key) {
        if (key == null || key.isBlank()) return false;
        int dot = key.lastIndexOf('.');
        String leaf = (dot >= 0 ? key.substring(dot + 1) : key).toLowerCase(Locale.ROOT);
        for (String suffix : SAFE_ID_SUFFIXES) {
            if (leaf.equals(suffix)
                    || (leaf.endsWith(suffix)
                            && !leaf.contains("secret")
                            && !leaf.contains("token")
                            && !leaf.contains("password"))) {
                return false;
            }
        }
        String lower = key.toLowerCase(Locale.ROOT);
        for (String token : SENSITIVE_KEY_TOKENS) {
            if (lower.contains(token)) return true;
        }
        return false;
    }

    public static String redactQuery(String rawQuery) {
        if (rawQuery == null || rawQuery.isBlank()) return null;
        var out = new StringBuilder("{");
        String[] pairs = rawQuery.split("&", 21);
        int count = Math.min(pairs.length, 20);
        for (int i = 0; i < count; i++) {
            if (i > 0) out.append(", ");
            String[] kv = pairs[i].split("=", 2);
            String key = decodeComponent(kv[0]);
            out.append(displayComponent(key, 48)).append('=');
            if (isSensitiveKey(key)) {
                out.append("[REDACTED]");
            } else if (kv.length == 2) {
                out.append(displayComponent(redact(decodeComponent(kv[1])), 80));
            }
        }
        if (pairs.length > 20) out.append(", ...");
        return out.append('}').toString();
    }

    private static String decodeComponent(String part) {
        String text = part;
        try {
            text = URLDecoder.decode(part, StandardCharsets.UTF_8);
        } catch (IllegalArgumentException ignored) {
            // Keep raw token if percent-encoding is malformed.
        }
        return text.replaceAll("[\\r\\n\\t]+", " ");
    }

    private static String displayComponent(String text, int maxLen) {
        return text.length() > maxLen ? text.substring(0, maxLen) + "..." : text;
    }

    private static String redactSecrets(String value, boolean quotedOnly) {
        var matches = SECRET.matcher(value);
        var safe = new StringBuilder();
        int copied = 0;
        while (matches.find(copied)) {
            int start = matches.end();
            safe.append(value, copied, start);
            if (quotedOnly && (start == value.length() || "\"'".indexOf(value.charAt(start)) < 0)) {
                copied = start;
                continue;
            }
            if (!quotedOnly && isSqlPlaceholder(value, start)) {
                safe.append('?');
                copied = start + 1;
                continue;
            }
            safe.append("[REDACTED]");
            copied = secretEnd(value, start);
            if (copied == value.length()) break;
        }
        return safe.append(value, copied, value.length()).toString();
    }

    private static boolean isSqlPlaceholder(String value, int start) {
        if (start >= value.length() || value.charAt(start) != '?') return false;
        return start + 1 == value.length() || " \t\n\r\f,);".indexOf(value.charAt(start + 1)) >= 0;
    }

    /**
     * Quoted SQL/JSON/exception values can contain doubled single-quotes, escaped quotes, or EOF.
     */
    private static int secretEnd(String value, int start) {
        if (start == value.length()) return start;
        char quote = value.charAt(start);
        if (quote == '"' || quote == '\'') {
            for (int index = start + 1; index < value.length(); index++) {
                char current = value.charAt(index);
                if (current == '\\') index++;
                else if (current == quote) {
                    if (quote == '\''
                            && index + 1 < value.length()
                            && value.charAt(index + 1) == '\'') {
                        index++;
                    } else {
                        return index + 1;
                    }
                }
            }
            return value.length();
        }
        int end = start;
        while (end < value.length() && " \t\n\r\f\u000b,;&}".indexOf(value.charAt(end)) < 0) end++;
        return end;
    }
}
