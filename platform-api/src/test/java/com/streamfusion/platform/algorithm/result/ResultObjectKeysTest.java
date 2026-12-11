package com.streamfusion.platform.algorithm.result;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.UUID;
import org.junit.jupiter.api.Test;

class ResultObjectKeysTest {
    @Test
    void acceptsLegacyAndStructuredAnnotatedKeys() {
        String id = UUID.randomUUID().toString();
        String shortId = id.substring(0, 8);
        assertThat(ResultObjectKeys.isValidAnnotatedKey("annotated/" + id + ".jpg", id)).isTrue();
        assertThat(
                        ResultObjectKeys.isValidAnnotatedKey(
                                "annotated/火焰检测/车棚_L2/2026-12-10/103522_" + shortId + ".jpg", id))
                .isTrue();
        assertThat(
                        ResultObjectKeys.isValidAnnotatedKey(
                                "annotated/火焰检测_T1001/2026-12-10/103522_火焰检测_" + shortId + ".jpg",
                                id))
                .isTrue();
        assertThat(
                        ResultObjectKeys.isValidAnnotatedKey(
                                "annotated/仓库监控_L3/2026-12-10/003005_未戴安全帽_" + id + ".jpg", id))
                .isTrue();
    }

    @Test
    void rejectsTraversalWrongPrefixOrUnboundEvidenceId() {
        String id = UUID.randomUUID().toString();
        String shortId = id.substring(0, 8);
        assertThat(ResultObjectKeys.isValidAnnotatedKey(null, id)).isFalse();
        assertThat(ResultObjectKeys.isValidAnnotatedKey("raw/" + id + ".jpg", id)).isFalse();
        assertThat(
                        ResultObjectKeys.isValidAnnotatedKey(
                                "annotated/火焰检测_T1001/2026-12-10/103522_火焰检测_00000000.jpg", id))
                .isFalse();
        assertThat(
                        ResultObjectKeys.isValidAnnotatedKey(
                                "annotated/../2026-12-10/103522_fire_" + shortId + ".jpg", id))
                .isFalse();
        assertThat(
                        ResultObjectKeys.isValidAnnotatedKey(
                                "annotated/火焰检测_T1001/not-a-date/103522_fire_" + shortId + ".jpg",
                                id))
                .isFalse();
        assertThat(
                        ResultObjectKeys.isValidAnnotatedKey(
                                "annotated/火焰检测_T1001/2026-12-10/103522_fire_" + shortId + ".png",
                                id))
                .isFalse();
        assertThat(
                        ResultObjectKeys.isValidAnnotatedKey(
                                "annotated/火焰检测/车棚_L2/not-a-date/103522_" + shortId + ".jpg", id))
                .isFalse();
        assertThat(
                        ResultObjectKeys.isValidAnnotatedKey(
                                "annotated/火焰%20检测_T1001/2026-12-10/103522_fire_"
                                        + shortId
                                        + ".jpg",
                                id))
                .isFalse();
    }
}
