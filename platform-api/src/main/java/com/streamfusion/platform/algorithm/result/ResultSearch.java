package com.streamfusion.platform.algorithm.result;

import com.streamfusion.platform.camera.group.CameraGroupTree;
import com.streamfusion.platform.common.pojo.dto.PageQueryDto;
import com.streamfusion.platform.common.util.PlatformTime;
import com.streamfusion.platform.common.validation.DecimalInput;
import jakarta.validation.constraints.Size;
import java.time.Clock;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.Collection;
import java.util.List;
import java.util.UUID;
import lombok.Getter;
import lombok.Setter;

/** Browser inputs are normalized once for the shared count/list predicate. */
@Getter
@Setter
public class ResultSearch extends PageQueryDto {
    public static LocalDateTime evidenceTimeoutCutoff(Clock clock) {
        return PlatformTime.nowMicros(clock).minusHours(72);
    }

    public enum ScopeMode {
        ALL_VISIBLE,
        SELECTED
    }

    private LocalDate dateFrom;
    private LocalDate dateTo;
    private ScopeMode scopeMode = ScopeMode.ALL_VISIBLE;

    @Size(max = 200)
    private List<String> groupIds = List.of();

    @Size(max = 2000)
    private List<String> cameraIds = List.of();

    private String taskId;
    private UUID eventId;

    @Size(max = 64)
    private String sourceNodeId;

    @Size(max = 64)
    private String reasonCode;

    @Size(max = 24)
    private String annotatedState;

    @Size(max = 16)
    private String runMode;

    public record Window(LocalDateTime from, LocalDateTime until) {}

    public record Filter(
            Window window,
            boolean selected,
            List<Long> groups,
            List<Long> cameras,
            Long taskId,
            String eventId,
            String sourceNodeId,
            String reasonCode,
            String annotatedState,
            String runMode) {}

    static Window window(LocalDate from, LocalDate to, Clock clock) {
        if (from == null && to == null) {
            to = LocalDate.now(clock.withZone(PlatformTime.ZONE));
            from = to.minusDays(6);
        }
        if (from == null
                || to == null
                || to.isBefore(from)
                || from.getYear() < 1000
                || to.getYear() >= 9999) throw invalidField("dateFrom");
        return new Window(from.atStartOfDay(), to.plusDays(1).atStartOfDay());
    }

    Filter filter(CameraGroupTree tree, Clock clock) {
        if (scopeMode == null || groupIds == null || cameraIds == null)
            throw invalidField("scopeMode");
        boolean selected = scopeMode == ScopeMode.SELECTED;
        if (!selected && (!groupIds.isEmpty() || !cameraIds.isEmpty()))
            throw invalidField("scopeMode");
        return new Filter(
                window(dateFrom, dateTo, clock),
                selected,
                tree.descendants(ids(groupIds, "groupIds")),
                ids(cameraIds, "cameraIds"),
                taskId == null ? null : DecimalInput.id(taskId, "taskId"),
                eventId == null ? null : eventId.toString(),
                sourceNodeId,
                reasonCode,
                annotatedState,
                runMode);
    }

    private static List<Long> ids(Collection<String> source, String field) {
        return source.stream().map(value -> DecimalInput.id(value, field)).distinct().toList();
    }
}
