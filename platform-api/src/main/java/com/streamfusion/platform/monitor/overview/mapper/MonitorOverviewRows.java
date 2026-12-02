package com.streamfusion.platform.monitor.overview.mapper;

import java.time.LocalDate;
import java.time.LocalDateTime;
import lombok.Getter;
import lombok.Setter;

/** Mutable read-only MyBatis projection types for {@link MonitorOverviewMapper}. */
public final class MonitorOverviewRows {
    private MonitorOverviewRows() {}

    @Getter
    @Setter
    public static class LabelCount {
        private String label;
        private long total;
    }

    @Getter
    @Setter
    public static class ObservationRow {
        private String label;
        private long total;
        private LocalDateTime latestObservedAt;
    }

    @Getter
    @Setter
    public static class DailyOperationRow {
        private LocalDate statDate;
        private String result;
        private long total;
    }

    @Getter
    @Setter
    public static class DailyCountRow {
        private LocalDate statDate;
        private long total;
    }

    @Getter
    @Setter
    public static class FailureRow {
        private Long id;
        private Long actorId;
        private String action;
        private String targetType;
        private String result;
        private String reasonCode;
        private String changes;
        private String actorName;
        private LocalDateTime createdAt;
    }

    @Getter
    @Setter
    public static class UserCountRow {
        private long total;
        private long enabled;
        private long pendingPassword;
        private long disabled;
        private long locked;
    }

    @Getter
    @Setter
    public static class RoleCountRow {
        private long total;
        private long enabled;
    }

    @Getter
    @Setter
    public static class MenuPageCountRow {
        private long total;
        private long enabled;
    }
}
