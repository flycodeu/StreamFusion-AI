package com.streamfusion.platform.algorithm.task.service.impl;

import static org.assertj.core.api.Assertions.*;

import com.streamfusion.platform.algorithm.task.pojo.dto.TaskConfigDto;
import com.streamfusion.platform.algorithm.task.pojo.vo.ObservationWindowVo;
import java.time.*;
import java.util.List;
import org.junit.jupiter.api.Test;

class ObservationCalendarTest {
    @Test
    void splitOvernightShiftAndPreserveCycleWhenRefreshingALease() {
        var from = Instant.parse("2026-12-03T13:00:00Z");
        var until = from.plus(Duration.ofHours(6));
        var night = new TaskConfigDto.Shift(List.of(4), LocalTime.of(22, 0), LocalTime.of(2, 0));
        var pause =
                new TaskConfigDto.Break(
                        LocalDateTime.parse("2026-12-04T00:10"),
                        LocalDateTime.parse("2026-12-04T00:20"));
        var weekly =
                new TaskConfigDto.Schedule(
                        TaskConfigDto.ScheduleMode.CONTINUOUS,
                        null,
                        null,
                        null,
                        null,
                        List.of(),
                        List.of(night),
                        List.of(pause));
        assertThat(ObservationCalendar.observations(weekly, from, from, until))
                .containsExactly(
                        new ObservationWindowVo(
                                Instant.parse("2026-12-03T14:00:00Z"),
                                Instant.parse("2026-12-03T16:10:00Z")),
                        new ObservationWindowVo(
                                Instant.parse("2026-12-03T16:20:00Z"),
                                Instant.parse("2026-12-03T18:00:00Z")));
        var everyTwoHours =
                new TaskConfigDto.Schedule(
                        TaskConfigDto.ScheduleMode.INTERVAL,
                        7200,
                        30,
                        null,
                        10,
                        List.of(),
                        List.of(),
                        List.of());
        assertThat(
                        ObservationCalendar.observations(
                                everyTwoHours,
                                from,
                                from.plusSeconds(7110),
                                from.plusSeconds(7410)))
                .containsExactly(
                        new ObservationWindowVo(from.plusSeconds(7200), from.plusSeconds(7230)));
    }
}
