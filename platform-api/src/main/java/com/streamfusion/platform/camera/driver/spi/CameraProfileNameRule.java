package com.streamfusion.platform.camera.driver.spi;

import java.util.Optional;

/** Infers a stream usage from a normalized source label. */
public interface CameraProfileNameRule {
    Optional<Match> match(String sourceLabel);

    record Match(String usage, String ruleId) {}
}
