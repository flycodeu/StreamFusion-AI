package com.streamfusion.platform.algorithm.catalog.pojo;

import com.fasterxml.jackson.databind.JsonNode;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.Valid;
import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.util.List;

public record ScenarioParameters(
        @Schema(description = "置信度阈值，范围 0.05～0.99") @DecimalMin("0.05") @DecimalMax("0.99")
                Double confidence,
        @Schema(description = "持续判定时长，单位秒") @Min(0) @Max(86400) Integer holdSeconds,
        @Schema(description = "告警冷却时长，单位秒") @Min(0) @Max(86400) Integer cooldownSeconds,
        @Schema(description = "目标与区域的命中方式") HitRule hitRule,
        @Schema(description = "面积重合最小占比，仅 OVERLAP 使用") @DecimalMin("0.0001") @DecimalMax("1")
                Double overlapFraction,
        @Schema(description = "与算法约定的可选扩展参数定义，最多 32 项") @Size(max = 32)
                List<@NotNull @Valid Extra> extras) {
    public enum ValueType {
        NUMBER,
        BOOLEAN,
        TEXT
    }

    public record Extra(
            @Schema(description = "节点参数编码") String key,
            @Schema(description = "配置页面显示名称") String label,
            @Schema(description = "数值、布尔或文本") ValueType type,
            @Schema(description = "场景默认值，留空时沿用算法默认") JsonNode defaultValue,
            @Schema(description = "数值参数下界，含边界值") Double min,
            @Schema(description = "数值参数上界，含边界值") Double max) {
        public boolean accepts(JsonNode value) {
            if (value == null || value.isNull()) return true;
            return switch (type) {
                case BOOLEAN -> value.isBoolean();
                case TEXT -> value.isTextual() && value.textValue().length() <= 256;
                case NUMBER ->
                        value.isNumber()
                                && Double.isFinite(value.doubleValue())
                                && (min == null || value.doubleValue() >= min)
                                && (max == null || value.doubleValue() <= max);
            };
        }
    }

    public enum HitRule {
        BOTTOM_CENTER,
        CENTER,
        OVERLAP
    }
}
