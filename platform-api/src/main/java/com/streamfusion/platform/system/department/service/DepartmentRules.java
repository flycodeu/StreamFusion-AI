package com.streamfusion.platform.system.department.service;

import com.streamfusion.platform.common.exception.BusinessException;
import com.streamfusion.platform.common.exception.ErrorCode;
import com.streamfusion.platform.common.exception.details.ValidationDetails;
import com.streamfusion.platform.common.validation.DecimalInput;
import com.streamfusion.platform.system.department.pojo.dto.DepartmentWriteDto;
import com.streamfusion.platform.system.department.pojo.entity.DepartmentEntity;
import com.streamfusion.platform.system.department.pojo.vo.DepartmentNodeVo;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import org.springframework.stereotype.Component;

/** Validation and pure tree structure/placement helpers for departments. */
@Component
public class DepartmentRules {
    public static final int MAX_NODES = 1000;
    public static final int MAX_DEPTH = 8;

    public record Values(Long parentId, String name, int sortOrder) {}

    public Values write(DepartmentWriteDto input) {
        if (input == null) throw invalid("department");
        if (!input.isParentIdProvided()) throw invalid("parentId");
        String name = name(input.getName());
        Integer order = input.getSortOrder();
        if (order == null || order < 0 || order > 10000) throw invalid("sortOrder");
        Long parentId =
                input.getParentId() == null
                        ? null
                        : DecimalInput.id(input.getParentId(), "parentId");
        return new Values(parentId, name, order);
    }

    public String name(String value) {
        String name = value == null ? null : value.strip();
        if (name == null || name.isEmpty() || name.codePointCount(0, name.length()) > 64) {
            throw invalid("name");
        }
        return name;
    }

    public long id(String value) {
        return DecimalInput.id(value, "id");
    }

    public long version(String value) {
        return DecimalInput.version(value, "version");
    }

    public List<Long> departmentIds(List<String> values) {
        if (values == null || values.size() > 20) throw invalid("departmentIds");
        Set<Long> ids = new LinkedHashSet<>();
        for (String value : values) {
            if (!ids.add(DecimalInput.id(value, "departmentIds"))) {
                throw invalid("departmentIds");
            }
        }
        return List.copyOf(ids);
    }

    public static void validatePlacement(
            Long parentId,
            Long movingId,
            Map<Long, DepartmentEntity> byId,
            Map<Long, List<DepartmentEntity>> children) {
        if (parentId != null && !byId.containsKey(parentId)) {
            throw BusinessException.error(ErrorCode.VALIDATION_ERROR);
        }
        for (Long current = parentId; current != null; current = byId.get(current).getParentId()) {
            if (current.equals(movingId)) throw BusinessException.error(ErrorCode.CONFLICT);
        }
        int top = parentId == null ? 1 : depth(parentId, byId, new HashSet<>()) + 1;
        int height = movingId == null ? 1 : height(movingId, children);
        if (top + height - 1 > MAX_DEPTH) throw BusinessException.error(ErrorCode.CONFLICT);
    }

    public static void uniqueSibling(Values values, Long currentId, List<DepartmentEntity> all) {
        String normalized = values.name().toLowerCase(Locale.ROOT);
        for (DepartmentEntity dept : all) {
            if (!dept.getId().equals(currentId)
                    && Objects.equals(dept.getParentId(), values.parentId())
                    && dept.getName().toLowerCase(Locale.ROOT).equals(normalized)) {
                throw BusinessException.error(ErrorCode.CONFLICT);
            }
        }
    }

    public static int depth(long id, Map<Long, DepartmentEntity> byId, Set<Long> seen) {
        if (!seen.add(id)) throw BusinessException.error(ErrorCode.INTERNAL_ERROR);
        DepartmentEntity node = byId.get(id);
        if (node == null) throw BusinessException.error(ErrorCode.INTERNAL_ERROR);
        int result = node.getParentId() == null ? 1 : 1 + depth(node.getParentId(), byId, seen);
        if (result > MAX_DEPTH) throw BusinessException.error(ErrorCode.INTERNAL_ERROR);
        return result;
    }

    public static int height(long id, Map<Long, List<DepartmentEntity>> children) {
        int result = 1;
        for (DepartmentEntity child : children.getOrDefault(id, List.of())) {
            result = Math.max(result, 1 + height(child.getId(), children));
        }
        return result;
    }

    public static Map<Long, DepartmentEntity> byId(List<DepartmentEntity> all) {
        Map<Long, DepartmentEntity> result = new HashMap<>();
        for (DepartmentEntity dept : all) result.put(dept.getId(), dept);
        return result;
    }

    public static Map<Long, List<DepartmentEntity>> children(List<DepartmentEntity> all) {
        Map<Long, List<DepartmentEntity>> result = new HashMap<>();
        for (DepartmentEntity dept : all) {
            result.computeIfAbsent(dept.getParentId(), ignored -> new ArrayList<>()).add(dept);
        }
        return result;
    }

    public static DepartmentNodeVo filtered(
            DepartmentEntity dept,
            Map<Long, List<DepartmentEntity>> children,
            Map<Long, Long> counts,
            String name) {
        List<DepartmentNodeVo> descendants = new ArrayList<>();
        for (DepartmentEntity child : children.getOrDefault(dept.getId(), List.of())) {
            DepartmentNodeVo matched = filtered(child, children, counts, name);
            if (matched != null) descendants.add(matched);
        }
        if (name != null && !dept.getName().contains(name) && descendants.isEmpty()) return null;
        return node(dept, counts.getOrDefault(dept.getId(), 0L), descendants);
    }

    public static DepartmentNodeVo node(
            DepartmentEntity dept, long memberCount, List<DepartmentNodeVo> children) {
        return new DepartmentNodeVo(
                dept.getId().toString(),
                string(dept.getParentId()),
                dept.getName(),
                dept.getSortOrder(),
                memberCount,
                dept.getVersion().toString(),
                List.copyOf(children));
    }

    public static String string(Long id) {
        return id == null ? null : id.toString();
    }

    private static BusinessException invalid(String field) {
        return BusinessException.error(
                ErrorCode.VALIDATION_ERROR,
                new ValidationDetails(List.of(ValidationDetails.FieldError.invalid(field))));
    }
}
