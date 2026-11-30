package com.streamfusion.platform.common.logging;

import static org.assertj.core.api.Assertions.assertThat;

import ch.qos.logback.classic.LoggerContext;
import ch.qos.logback.classic.PatternLayout;
import ch.qos.logback.classic.spi.LoggingEvent;
import ch.qos.logback.classic.spi.ThrowableProxy;
import org.junit.jupiter.api.Test;

class LogRedactorTest {
    @Test
    void hidesEscapedQuotesAndBackslashesWithoutRemovingFollowingFields() {
        String json = "{\"password\": \"head\\\"tail-secret\\\\ending\", \"status\": \"ok\"}";
        String exception = "{'token': 'head\\'tail-secret', 'status': 'ok'}";

        assertThat(LogRedactor.redact(json))
                .isEqualTo("{\"password\": [REDACTED], \"status\": \"ok\"}");
        assertThat(LogRedactor.redact(exception))
                .isEqualTo("{'token': [REDACTED], 'status': 'ok'}");
    }

    @Test
    void hidesUnterminatedQuotedValuesIncludingDanglingEscapes() {
        for (String value :
                new String[] {
                    "password=\"head\\\"tail-secret with spaces",
                    "token='head\\'tail-secret with spaces\\",
                    "password=\"",
                    "token='\\"
                }) {
            assertThat(LogRedactor.redact(value))
                    .endsWith("[REDACTED]")
                    .doesNotContain("tail-secret", "with spaces");
        }
    }

    @Test
    void quotedSecretsCannotLoseEscapeBoundariesDuringBearerReplacement() {
        for (String value :
                new String[] {
                    "authorization=\"Bearer head\\\"tail-secret\" status=ok",
                    "password=\"Bearer head\\\"tail-secret\" status=ok",
                    "token='Bearer head\\'tail-secret' status=ok"
                }) {
            assertThat(LogRedactor.redact(value))
                    .endsWith("[REDACTED] status=ok")
                    .doesNotContain("tail-secret");
        }
        assertThat(LogRedactor.redact("authorization=Bearer raw-secret status=ok"))
                .doesNotContain("raw-secret")
                .endsWith("status=ok");
    }

    @Test
    void preservesExistingUrlBearerAndUnquotedValueBoundaries() {
        assertThat(
                        LogRedactor.redact(
                                "password=first;status=ok token=second&count=2 rtsp://alice:private@camera/live Bearer third"))
                .isEqualTo(
                        "password=[REDACTED];status=ok token=[REDACTED]&count=2 rtsp://[REDACTED]@camera/live Bearer [REDACTED]");
        assertThat(LogRedactor.redact("status=ok path=/health"))
                .isEqualTo("status=ok path=/health");
    }

    @Test
    void scansLongEscapedValuesWithoutRecursiveRegexBacktracking() {
        String value = "password=\"" + "\\\"".repeat(20000) + "tail-secret\" status=ok";
        assertThat(LogRedactor.redact(value)).isEqualTo("password=[REDACTED] status=ok");
        assertThat(LogRedactor.redact("x".repeat(20000))).hasSize(16384);
    }

    @Test
    void hidesBcryptAndArgon2PasswordHashes() {
        String bcrypt = "$2b$12$" + "A".repeat(53);
        String argon2 = "$argon2id$v=19$m=65536,t=3,p=1$c2FsdHNhbHQ$aGFzaGhhc2g";
        String value = "hash=" + bcrypt + " other=" + argon2 + " status=ok";
        assertThat(LogRedactor.redact(value))
                .isEqualTo("hash=[REDACTED] other=[REDACTED] status=ok")
                .doesNotContain(bcrypt, argon2);
        assertThat(LogRedactor.redact("==> Parameters: " + argon2 + "(String), ok(String)"))
                .isEqualTo("==> Parameters: [REDACTED](String), ok(String)");
    }

    @Test
    void preservesBareSqlBindPlaceholdersWhileRedactingRealSecrets() {
        assertThat(
                        LogRedactor.redact(
                                "UPDATE sys_user SET password = ?, updated_at = ? WHERE (id = ? AND password = ?)"))
                .isEqualTo(
                        "UPDATE sys_user SET password = ?, updated_at = ? WHERE (id = ? AND password = ?)");
        assertThat(LogRedactor.redact("SET password=?")).isEqualTo("SET password=?");
        assertThat(LogRedactor.redact("password=?secret")).isEqualTo("password=[REDACTED]");
        assertThat(LogRedactor.redact("password=?&next=1")).isEqualTo("password=[REDACTED]&next=1");
        assertThat(LogRedactor.redact("{\"password\": \"?\", \"ok\": true}"))
                .isEqualTo("{\"password\": [REDACTED], \"ok\": true}");
        assertThat(LogRedactor.isSensitiveKey("id")).isFalse();
        assertThat(LogRedactor.isSensitiveKey("sourceIds")).isFalse();
        assertThat(LogRedactor.isSensitiveKey("encryptionKeyId")).isFalse();
        assertThat(LogRedactor.isSensitiveKey("newHash")).isTrue();
        assertThat(LogRedactor.isSensitiveKey("apiToken")).isTrue();
        assertThat(LogRedactor.redactQuery("page=1&size=20&apiKey=secret123"))
                .isEqualTo("{page=1, size=20, apiKey=[REDACTED]}");
    }

    @Test
    void masksWholeDecodedQueryComponentsBeforeApplyingDisplayLimits() {
        String credentials = "fixture-user:" + "private".repeat(20);
        String key = "x".repeat(50);
        String raw =
                "source=rtsp%3A%2F%2F"
                        + credentials
                        + "%40camera%2Flive"
                        + "&"
                        + key
                        + "Token=fixture-token"
                        + "&name="
                        + "n".repeat(90);

        assertThat(LogRedactor.redactQuery(raw))
                .isEqualTo(
                        "{source=rtsp://[REDACTED]@camera/live, "
                                + "x".repeat(48)
                                + "...=[REDACTED], name="
                                + "n".repeat(80)
                                + "...}");
    }

    @Test
    void hidesSqlDoubledSingleQuotesAndSuffixedSecretColumnsWithoutMaskingIdsOrCounts() {
        String sqlQuotes =
                "UPDATE sys_user SET password = 'head''middle''tail-secret', nickname = 'O''Reilly' WHERE id = 7";
        assertThat(LogRedactor.redact(sqlQuotes))
                .isEqualTo(
                        "UPDATE sys_user SET password = [REDACTED], nickname = 'O''Reilly' WHERE id = 7")
                .doesNotContain("middle", "tail-secret");
        assertThat(LogRedactor.redact("SET password = '''', status = 1"))
                .isEqualTo("SET password = [REDACTED], status = 1");
        assertThat(
                        LogRedactor.redact(
                                "UPDATE t SET token_hash = 'digest-secret', secret_tag = 'gcm-tag', password_hash = ?, token_count = 3, token_id = 9"))
                .isEqualTo(
                        "UPDATE t SET token_hash = [REDACTED], secret_tag = [REDACTED], password_hash = ?, token_count = 3, token_id = 9");
    }

    @Test
    void exceptionAndMessageConvertersUseTheSameQuotedValueBoundary() {
        var context = new LoggerContext();
        try {
            var layout = new PatternLayout();
            layout.setContext(context);
            layout.getInstanceConverterMap().put("safeMessage", SafeMessageConverter::new);
            layout.getInstanceConverterMap().put("safeException", SafeExceptionConverter::new);
            layout.setPattern("%safeMessage%n%safeException");
            layout.start();
            var event = new LoggingEvent();
            event.setMessage("password=\"head\\\"message-tail\" status=ok");
            event.setThrowableProxy(
                    new ThrowableProxy(new IllegalStateException("token='head\\'exception-tail'")));
            assertThat(layout.doLayout(event))
                    .contains("[REDACTED]", "status=ok", "IllegalStateException")
                    .doesNotContain("message-tail", "exception-tail");
            layout.stop();
        } finally {
            context.stop();
        }
    }
}
