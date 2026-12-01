package com.streamfusion.platform.camera.driver.profile;

import com.streamfusion.platform.camera.driver.spi.CameraProfileNameRule;
import java.util.List;
import java.util.Locale;
import org.springframework.stereotype.Component;

/** Display/selection hints only. Never derives a channel or profile identity from a name. */
@Component
public final class CameraStreamClassification {
    private final List<CameraProfileNameRule> rules;

    public CameraStreamClassification(List<CameraProfileNameRule> rules) {
        this.rules = List.copyOf(rules);
    }

    public Result classify(String usage, String origin, String sourceName) {
        if ("MANUAL".equals(origin) || usage != null && !"UNKNOWN".equals(usage))
            return new Result(usage, origin, null);
        String name = sourceName == null ? "" : sourceName.trim().toLowerCase(Locale.ROOT);
        for (var rule : rules) {
            var match = rule.match(name);
            if (match.isPresent()) {
                var inferred = match.get();
                return new Result(inferred.usage(), "NAME_RULE", inferred.ruleId());
            }
        }
        return new Result("UNKNOWN", "UNKNOWN", null);
    }

    public record Result(String usageHint, String origin, String rule) {}
}
