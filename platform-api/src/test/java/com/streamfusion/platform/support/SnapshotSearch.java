package com.streamfusion.platform.support;

import com.jayway.jsonpath.Configuration;
import com.jayway.jsonpath.JsonPath;
import com.jayway.jsonpath.Option;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.List;

/** H2 test adapter for the JSON_SEARCH paths used by the published task list. */
public final class SnapshotSearch {
    private static final Configuration PATHS =
            Configuration.defaultConfiguration()
                    .addOptions(Option.ALWAYS_RETURN_LIST, Option.SUPPRESS_EXCEPTIONS);

    private SnapshotSearch() {}

    public static String jsonSearch(
            Connection connection,
            String document,
            String mode,
            String pattern,
            String escape,
            String... paths)
            throws SQLException {
        if (document == null) return null;
        if (!"one".equals(mode) || !"!".equals(escape)) throw new IllegalArgumentException();
        var root = JsonPath.using(PATHS).parse(document);
        try (var like = connection.prepareStatement("SELECT ? LIKE ? ESCAPE '!'")) {
            like.setString(2, pattern);
            for (String path : paths) {
                for (String value : root.<List<String>>read(path)) {
                    like.setString(1, value);
                    try (var result = like.executeQuery()) {
                        result.next();
                        if (result.getBoolean(1)) return path;
                    }
                }
            }
            return null;
        }
    }
}
