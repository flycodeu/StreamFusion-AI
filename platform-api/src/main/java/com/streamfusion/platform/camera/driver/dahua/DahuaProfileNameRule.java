package com.streamfusion.platform.camera.driver.dahua;

import com.streamfusion.platform.camera.driver.spi.CameraProfileNameRule;
import java.util.Optional;
import java.util.regex.Pattern;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;

@Component
@Order(0)
public class DahuaProfileNameRule implements CameraProfileNameRule {
    private static final Pattern NAME =
            Pattern.compile("mediaprofile_channel[0-9]+_(mainstream|substream1|substream2)");

    @Override
    public Optional<Match> match(String sourceLabel) {
        var stream = NAME.matcher(sourceLabel);
        if (!stream.matches()) return Optional.empty();
        var usage =
                switch (stream.group(1)) {
                    case "mainstream" -> "MAIN";
                    case "substream1" -> "SUB";
                    default -> "THIRD";
                };
        return Optional.of(new Match(usage, "DAHUA_PROFILE_NAME_V1"));
    }
}
