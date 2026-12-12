package com.streamfusion.platform.algorithm.task.service.impl;

import static org.assertj.core.api.Assertions.*;

import com.streamfusion.platform.algorithm.task.pojo.dto.TaskConfigDto;
import com.streamfusion.platform.algorithm.task.pojo.vo.ObservationWindowVo;
import java.time.*;
import java.util.List;
import org.junit.jupiter.api.Test;

class ObservationCalendarTest {
    @Test
    void authorizedVideoCannotCrossTriggersOrShutdownsEvenWhenWindowsMerge() {
        var start = Instant.parse("2026-12-03T13:00:00Z");
        var everyTen = framePlan(10, List.of(), List.of());
        assertThat(ObservationCalendar.coversClip(everyTen, start, start, start.plusSeconds(10)))
                .isTrue();
        assertThat(ObservationCalendar.coversClip(everyTen, start, start, start.plusSeconds(11)))
                .isFalse();
        var local = LocalDateTime.ofInstant(start, ObservationCalendar.ZONE);
        var paused =
                framePlan(
                        90,
                        List.of(),
                        List.of(
                                new TaskConfigDto.Break(
                                        local.plusSeconds(2), local.plusSeconds(3))));
        assertThat(ObservationCalendar.coversClip(paused, start, start, start.plusSeconds(5)))
                .isFalse();
        assertThat(
                        ObservationCalendar.coversClip(
                                paused, start, start.plusSeconds(3), start.plusSeconds(5)))
                .isTrue();
        var midnight = Instant.parse("2026-12-03T16:00:00Z");
        var fixed =
                framePlan(
                        null, List.of(LocalTime.of(0, 0, 10), LocalTime.of(23, 59, 40)), List.of());
        assertThat(ObservationCalendar.coversClip(fixed, start, midnight, midnight.plusSeconds(10)))
                .isTrue();
        assertThat(ObservationCalendar.coversClip(fixed, start, midnight, midnight.plusSeconds(11)))
                .isFalse();
    }

    @Test
    void renewalKeepsPendingFramesButCannotBackdateAStartOrCrossAPause() {
        var anchor = Instant.parse("2026-12-03T13:00:00Z");
        var now = anchor.plusSeconds(31);
        var until = now.plusSeconds(45);
        var end = anchor.plusSeconds(40);
        var plan = framePlan(90, List.of(), List.of());
        assertThat(ObservationCalendar.grant(plan, anchor, now, until, anchor))
                .containsExactly(new ObservationWindowVo(anchor, end));
        assertThat(ObservationCalendar.grant(plan, anchor, now, until, anchor.plusSeconds(8)))
                .containsExactly(new ObservationWindowVo(anchor.plusSeconds(8), end));
        assertThat(ObservationCalendar.grant(plan, anchor, now, until, null))
                .containsExactly(new ObservationWindowVo(now, end));

        var local = LocalDateTime.ofInstant(anchor, ObservationCalendar.ZONE);
        var pause = new TaskConfigDto.Break(local.plusSeconds(15), local.plusSeconds(25));
        var interrupted = framePlan(90, List.of(), List.of(pause));
        assertThat(ObservationCalendar.grant(interrupted, anchor, now, until, anchor))
                .containsExactly(new ObservationWindowVo(anchor.plusSeconds(25), end));
        assertThat(ObservationCalendar.grant(interrupted, anchor, end, until, anchor)).isEmpty();
    }

    @Test
    void renewalUsesOnlyTheCurrentClockTriggerEvenWhenWindowsOverlapAcrossMidnight() {
        var midnight = Instant.parse("2026-12-03T16:00:00Z");
        var anchor = midnight.minusSeconds(120);
        var plan =
                framePlan(
                        null, List.of(LocalTime.of(0, 0, 10), LocalTime.of(23, 59, 40)), List.of());
        var until = midnight.plusSeconds(45);
        assertThat(ObservationCalendar.grant(plan, anchor, midnight, until, anchor))
                .containsExactly(new ObservationWindowVo(midnight.minusSeconds(20), until));
        assertThat(ObservationCalendar.grant(plan, anchor, midnight.plusSeconds(10), until, anchor))
                .containsExactly(new ObservationWindowVo(midnight.plusSeconds(10), until));
    }

    private static TaskConfigDto.Schedule framePlan(
            Integer interval, List<LocalTime> times, List<TaskConfigDto.Break> pauses) {
        return new TaskConfigDto.Schedule(
                TaskConfigDto.ScheduleMode.INTERVAL,
                interval,
                null,
                2,
                40,
                times,
                List.of(),
                pauses);
    }

    @Test
    void lastSampleMustFitBeforeTheNextTriggerAcrossMidnight() {
        var plan =
                new TaskConfigDto.Schedule(
                        TaskConfigDto.ScheduleMode.INTERVAL,
                        null,
                        null,
                        3,
                        180,
                        List.of(LocalTime.of(0, 1), LocalTime.of(23, 59), LocalTime.NOON),
                        List.of(),
                        List.of());
        assertThat(ObservationCalendar.shortestFrameWindow(plan)).isEqualTo(120);
    }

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
        assertThat(
                        ObservationCalendar.coversClip(
                                weekly,
                                from.plusSeconds(3700),
                                from.plusSeconds(3699),
                                from.plusSeconds(3701)))
                .isFalse();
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
