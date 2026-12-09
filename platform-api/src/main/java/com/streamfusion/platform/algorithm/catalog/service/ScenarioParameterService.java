package com.streamfusion.platform.algorithm.catalog.service;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.streamfusion.platform.algorithm.catalog.config.ScenarioContracts;
import com.streamfusion.platform.algorithm.catalog.pojo.ScenarioParameters;
import com.streamfusion.platform.algorithm.catalog.pojo.ScenarioParameters.Extra;
import com.streamfusion.platform.algorithm.catalog.pojo.ScenarioParameters.HitRule;
import com.streamfusion.platform.algorithm.catalog.pojo.ScenarioParameters.ValueType;
import com.streamfusion.platform.algorithm.catalog.pojo.vo.ScenarioContractVo;
import com.streamfusion.platform.common.exception.BusinessException;
import com.streamfusion.platform.common.exception.ErrorCode;
import com.streamfusion.platform.common.exception.details.ValidationDetails;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

@Service
@RequiredArgsConstructor
public class ScenarioParameterService {
    private final ScenarioContracts contracts;
    private final ObjectMapper json;

    public Map<String, ScenarioContractVo> contracts() {
        var result = new TreeMap<String, ScenarioContractVo>();
        contracts
                .getScenarioContracts()
                .keySet()
                .forEach(code -> result.put(code, resolve(code, null)));
        return result;
    }

    public ScenarioContractVo resolve(String code, String stored) {
        var fallback = transportDefaults(code);
        if (stored == null) {
            return new ScenarioContractVo("standard-1", fallback);
        }
        try {
            var saved = json.readValue(stored, ScenarioParameters.class);
            var hitRule = saved.hitRule() != null ? saved.hitRule() : fallback.hitRule();
            var overlap =
                    hitRule == HitRule.OVERLAP
                            ? (saved.overlapFraction() != null ? saved.overlapFraction() : 0.5)
                            : null;
            var merged =
                    new ScenarioParameters(
                            saved.confidence() != null ? saved.confidence() : fallback.confidence(),
                            saved.holdSeconds() != null
                                    ? saved.holdSeconds()
                                    : fallback.holdSeconds(),
                            saved.cooldownSeconds() != null
                                    ? saved.cooldownSeconds()
                                    : fallback.cooldownSeconds(),
                            hitRule,
                            overlap,
                            saved.extras() == null ? List.of() : saved.extras());
            return new ScenarioContractVo(
                    merged.extras().isEmpty() ? "standard-1" : "standard-2", merged);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("Invalid scenario defaults for " + code, e);
        }
    }

    private static BusinessException invalidExtras() {
        return BusinessException.error(
                ErrorCode.VALIDATION_ERROR,
                new ValidationDetails(List.of(ValidationDetails.FieldError.invalid("extras"))));
    }

    // TaskSpec 2.1 standard-1 requires three numeric fields and a geometric hit rule.
    private ScenarioParameters transportDefaults(String code) {
        boolean phone = "phone_playing".equals(code);
        var rule =
                phone
                                || "fire_detect".equals(code)
                                || !contracts.getScenarioContracts().containsKey(code)
                        ? HitRule.CENTER
                        : HitRule.BOTTOM_CENTER;
        return new ScenarioParameters(0.60, phone ? 180 : 2, 60, rule, null, List.of());
    }

    public String encode(ScenarioParameters values, List<Extra> previous, boolean published) {
        var old = new HashMap<String, Extra>();
        previous.forEach(d -> old.put(d.key(), d));
        var definitions = values.extras() == null ? previous : values.extras();
        var saved = new ArrayList<Extra>();
        var keys = new HashSet<String>();
        for (var d : definitions) {
            if (d == null
                    || d.key() == null
                    || !d.key().matches("[a-z][A-Za-z0-9_]{0,63}")
                    || Set.of(
                                    "confidence",
                                    "holdSeconds",
                                    "cooldownSeconds",
                                    "hitRule",
                                    "overlapFraction",
                                    "constructor",
                                    "prototype")
                            .contains(d.key())
                    || d.label() == null
                    || d.label().isBlank()
                    || d.label().length() > 64
                    || !keys.add(d.key())
                    || d.type() == null
                    || (d.min() != null || d.max() != null) && d.type() != ValueType.NUMBER
                    || d.min() != null && !Double.isFinite(d.min())
                    || d.max() != null && !Double.isFinite(d.max())
                    || d.min() != null && d.max() != null && d.min() > d.max()
                    || !d.accepts(d.defaultValue())) throw invalidExtras();
            var original = old.get(d.key());
            if (published
                    && original != null
                    && (d.type() != original.type()
                            || d.min() != null
                                    && (original.min() == null || d.min() > original.min())
                            || d.max() != null
                                    && (original.max() == null || d.max() < original.max())))
                throw invalidExtras();
            saved.add(
                    new Extra(
                            d.key(),
                            d.label().strip(),
                            d.type(),
                            d.defaultValue(),
                            d.min(),
                            d.max()));
        }
        if (published && !keys.containsAll(old.keySet())) throw invalidExtras();
        values =
                new ScenarioParameters(
                        values.confidence(),
                        values.holdSeconds(),
                        values.cooldownSeconds(),
                        values.hitRule(),
                        values.overlapFraction(),
                        saved);
        if ((values.hitRule() == HitRule.OVERLAP) != (values.overlapFraction() != null))
            throw BusinessException.error(
                    ErrorCode.VALIDATION_ERROR,
                    new ValidationDetails(
                            List.of(ValidationDetails.FieldError.invalid("defaults"))));
        try {
            return json.writeValueAsString(values);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException(e);
        }
    }
}
