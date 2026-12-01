package com.streamfusion.platform.camera.driver.onvif;

import com.streamfusion.platform.camera.driver.spi.CameraProfileNameRule;
import java.util.Optional;
import org.springframework.stereotype.Component;

@Component
public class OnvifProfileNameRule implements CameraProfileNameRule {
    @Override
    public Optional<Match> match(String sourceLabel) {
        return switch (sourceLabel) {
            case "mainstream" -> result("MAIN");
            case "substream", "substream1" -> result("SUB");
            case "thirdstream", "substream2" -> result("THIRD");
            default -> Optional.empty();
        };
    }

    private static Optional<Match> result(String usage) {
        return Optional.of(new Match(usage, "ONVIF_STREAM_NAME_V1"));
    }
}
