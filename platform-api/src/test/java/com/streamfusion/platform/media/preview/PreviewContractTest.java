package com.streamfusion.platform.media.preview;

import static com.streamfusion.platform.support.AccessDriverFixtures.profileClassification;
import static org.assertj.core.api.Assertions.assertThat;

import com.streamfusion.platform.camera.device.entity.CameraProfileEntity;
import com.streamfusion.platform.camera.driver.profile.CameraStreamClassification;
import org.junit.jupiter.api.Test;

class PreviewContractTest {
    private final CameraStreamClassification classification = profileClassification();

    @Test
    void usagePreservesExplicitAdapterClassification() {
        var profile = new CameraProfileEntity();
        profile.setUsageHint("SUB");
        profile.setUsageOrigin("DEVICE_REPORTED");
        profile.setSourceLabel("MediaProfile_Channel2_MainStream");

        assertThat(
                        classification
                                .classify(
                                        profile.getUsageHint(),
                                        profile.getUsageOrigin(),
                                        profile.getSourceLabel())
                                .usageHint())
                .isEqualTo("SUB");
    }

    @Test
    void nameRulesOnlyApplyWhenUsageIsUnknown() {
        var profile = new CameraProfileEntity();
        profile.setUsageHint("UNKNOWN");
        profile.setUsageOrigin("UNKNOWN");
        profile.setSourceLabel("MediaProfile_Channel2_MainStream");

        assertThat(
                        classification
                                .classify(
                                        profile.getUsageHint(),
                                        profile.getUsageOrigin(),
                                        profile.getSourceLabel())
                                .usageHint())
                .isEqualTo("MAIN");
    }

    @Test
    void offerAndAnswerDoNotExposeSdpInToString() {
        var offer = new PreviewModels.Offer("v=0 secret-transport");
        var answer = new PreviewModels.Answer("v=0 secret-answer", "answer");
        assertThat(offer.toString()).doesNotContain("secret");
        assertThat(answer.toString()).doesNotContain("secret");
    }
}
