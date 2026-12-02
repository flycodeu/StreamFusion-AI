package com.streamfusion.platform.algorithm.catalog;

import java.time.Instant;

public final class CatalogModels {
    private CatalogModels() {}

    public record CreateScene(String name, String scenarioCode, String category) {}

    public record UpdateScene(String name, String category, String version) {}

    public record CreateCategory(String code, String name) {}

    public record UpdateCategory(String name, String version) {}

    public record Category(String id, String code, String name, String version, long usageCount) {}

    public record CategoryOption(String code, String name) {}

    public record Edit(String version) {}

    public record Scene(
            String id,
            String scenarioCode,
            String name,
            String category,
            String categoryName,
            boolean enabled,
            String version,
            String createdBy,
            String updatedBy,
            Instant createdAt,
            Instant updatedAt) {}
}
