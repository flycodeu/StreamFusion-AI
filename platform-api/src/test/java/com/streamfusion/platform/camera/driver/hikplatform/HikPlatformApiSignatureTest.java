package com.streamfusion.platform.camera.driver.hikplatform;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class HikPlatformApiSignatureTest {
    @Test
    void platformSignatureMatchesLocalOfficialArtemisSdk1115Vector() {
        // Generated with com.hikvision.ga:artemis-http-client:1.1.15.RELEASE SignUtil.sign.
        var headers =
                HikPlatformApi.signedHeaders(
                        "dummy-key",
                        "dummy-secret",
                        "/artemis/api/resource/v2/camera/search",
                        "1700000000000",
                        "fixture-nonce");
        assertThat(headers.get("x-ca-signature"))
                .isEqualTo("sP/ban0w3gG0Ry6K+bs5nezbqAKveSG5PBxPFqkVqZk=");
        assertThat(headers.get("x-ca-signature-headers"))
                .isEqualTo("x-ca-key,x-ca-nonce,x-ca-timestamp");
    }
}
