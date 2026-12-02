package com.streamfusion.platform;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;

class ModuleSourceBoundaryTest {
    private static final String BASE_PACKAGE = "com.streamfusion.platform.";
    private static final Pattern IMPORT =
            Pattern.compile(
                    "^import (?:static )?" + Pattern.quote(BASE_PACKAGE) + "([^;]+);",
                    Pattern.MULTILINE);
    private static final Pattern PERSISTENCE =
            Pattern.compile("(?:^|\\.)(?:entity|mapper)(?:\\.|$)");

    @Test
    void modulesUseTheIntroducedServiceBoundaries() throws IOException {
        Path base = Path.of("src/main/java/com/streamfusion/platform");
        var violations = new ArrayList<String>();
        try (var sources = Files.walk(base)) {
            for (Path source : sources.filter(path -> path.toString().endsWith(".java")).toList()) {
                Path relative = base.relativize(source);
                var imports = IMPORT.matcher(Files.readString(source));
                while (imports.find()) {
                    if (forbidden(relative.getName(0).toString(), imports.group(1))) {
                        violations.add(relative + " imports " + imports.group(1));
                    }
                }
            }
        }
        assertThat(violations).isEmpty();
    }

    private static boolean forbidden(String owner, String dependency) {
        String module = dependency.substring(0, dependency.indexOf('.'));
        if (owner.equals("common")) return !module.equals("common");
        if (owner.equals("audit")) return !List.of("audit", "common").contains(module);
        if (owner.equals("system") && dependency.startsWith("monitor.security.")) return true;
        if (owner.equals("camera") && module.equals("media")) return true;
        if (owner.equals("storage") && module.equals("camera")) return true;
        if (dependency.startsWith("system.access.mapper.") && !owner.equals("system")) return true;
        if (!PERSISTENCE.matcher(dependency).find()) return false;
        return (owner.equals("media") && module.equals("camera"))
                || (owner.equals("monitor")
                        && List.of("storage", "camera", "media", "inspection").contains(module))
                || (owner.equals("inspection") && List.of("storage", "camera").contains(module))
                || (owner.equals("system") && List.of("audit", "monitor").contains(module));
    }
}
