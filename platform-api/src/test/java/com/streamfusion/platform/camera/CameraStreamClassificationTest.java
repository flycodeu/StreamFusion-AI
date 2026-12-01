package com.streamfusion.platform.camera;

import static com.streamfusion.platform.support.AccessDriverFixtures.profileClassification;
import static org.assertj.core.api.Assertions.assertThat;

import com.streamfusion.platform.camera.driver.profile.CameraStreamClassification;
import org.junit.jupiter.api.Test;

class CameraStreamClassificationTest {
    private static final CameraStreamClassification CLASSIFICATION = profileClassification();

    @Test
    void recognizesKnownNamesWithoutTreatingNamesAsIdentities() {
        assertThat(hint("mainStream")).isEqualTo("MAIN");
        assertThat(hint("MediaProfile_Channel2_MainStream")).isEqualTo("MAIN");
        assertThat(hint("subStream")).isEqualTo("SUB");
        assertThat(hint("MediaProfile_Channel1_SubStream1")).isEqualTo("SUB");
        assertThat(hint("thirdStream")).isEqualTo("THIRD");
        assertThat(hint("MediaProfile_Channel2_SubStream2")).isEqualTo("THIRD");
        assertThat(hint("MainStreamForAnotherView")).isEqualTo("UNKNOWN");
        assertThat(hint("Profile_1")).isEqualTo("UNKNOWN");
        assertThat(hint(null)).isEqualTo("UNKNOWN");
        assertThat(CLASSIFICATION.classify("CUSTOM", "MANUAL", "mainStream").usageHint())
                .isEqualTo("CUSTOM");
        assertThat(CLASSIFICATION.classify("SUB", "DEVICE_REPORTED", "mainStream").usageHint())
                .isEqualTo("SUB");
    }

    private String hint(String name) {
        return CLASSIFICATION.classify("UNKNOWN", "UNKNOWN", name).usageHint();
    }
}
