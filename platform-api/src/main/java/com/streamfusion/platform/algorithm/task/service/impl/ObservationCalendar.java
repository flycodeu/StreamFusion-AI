package com.streamfusion.platform.algorithm.task.service.impl;

import com.streamfusion.platform.algorithm.task.pojo.dto.TaskConfigDto;
import com.streamfusion.platform.algorithm.task.pojo.vo.ObservationWindowVo;
import com.streamfusion.platform.common.util.PlatformTime;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

final class ObservationCalendar {
    private ObservationCalendar() {}

    static final ZoneId ZONE = PlatformTime.ZONE;

    // The worker may finish earlier on successful observations.
    static int durationSeconds(TaskConfigDto.Schedule plan) {
        return plan.observeSeconds() != null ? plan.observeSeconds() : plan.timeoutSeconds();
    }

    static double shortestFrameWindow(TaskConfigDto.Schedule plan) {
        if (plan.intervalSeconds() != null)
            return Math.min(plan.timeoutSeconds(), plan.intervalSeconds());
        var times = plan.times().stream().sorted().toList();
        long previous = times.getLast().toNanoOfDay() - Duration.ofDays(1).toNanos();
        double shortest = plan.timeoutSeconds();
        for (var time : times) {
            long current = time.toNanoOfDay();
            shortest = Math.min(shortest, (current - previous) / 1_000_000_000.0);
            previous = current;
        }
        return shortest;
    }

    /** Retain queued captures only in the current trigger's uninterrupted authorized segment. */
    static List<ObservationWindowVo> grant(
            TaskConfigDto.Schedule plan,
            Instant anchor,
            Instant from,
            Instant until,
            Instant activeSince) {
        if (plan.observeFrames() == null
                || activeSince == null
                || !activeSince.isBefore(from)
                || !anchor.isBefore(from)) return observations(plan, anchor, from, until);
        var trigger = triggerAt(plan, anchor, from);
        var start = trigger.isBefore(activeSince) ? activeSince : trigger;
        return observations(plan, anchor, start, until).stream()
                .filter(window -> window.end().isAfter(from))
                .toList();
    }

    private static Instant triggerAt(TaskConfigDto.Schedule plan, Instant anchor, Instant at) {
        if (plan.intervalSeconds() != null)
            return intervalStart(anchor, at, plan.intervalSeconds());
        var local = at.atZone(ZONE);
        return plan.times().stream()
                .map(time -> local.toLocalDate().atTime(time).atZone(ZONE))
                .map(t -> t.isAfter(local) ? t.minusDays(1) : t)
                .max(Comparator.naturalOrder())
                .orElseThrow()
                .toInstant();
    }

    /** A clip cannot cross a closure or borrow time from an adjacent observation cycle. */
    static boolean coversClip(
            TaskConfigDto.Schedule plan, Instant anchor, Instant from, Instant until) {
        if (from.isBefore(anchor) || !from.isBefore(until)) return false;
        if (plan.mode() != TaskConfigDto.ScheduleMode.CONTINUOUS
                && !triggerAt(plan, anchor, from)
                        .equals(triggerAt(plan, anchor, until.minusNanos(1)))) return false;
        return observations(plan, anchor, from, until)
                .equals(List.of(new ObservationWindowVo(from, until)));
    }

    private static Instant intervalStart(Instant anchor, Instant at, long period) {
        long elapsed = Duration.between(anchor, at).getSeconds();
        return anchor.plusSeconds(Math.max(0, Math.floorDiv(elapsed, period)) * period);
    }

    static List<ObservationWindowVo> observations(
            TaskConfigDto.Schedule plan, Instant anchor, Instant from, Instant until) {
        var allowed = windows(plan, from, until);
        if (plan.mode() == TaskConfigDto.ScheduleMode.CONTINUOUS) return allowed;
        int duration = durationSeconds(plan);
        var output = new ArrayList<ObservationWindowVo>();
        for (var window : allowed) {
            if (plan.intervalSeconds() != null) {
                long period = plan.intervalSeconds();
                for (var start = intervalStart(anchor, window.start(), period);
                        start.isBefore(window.end());
                        start = start.plusSeconds(period))
                    intersect(output, window, start, duration);
            } else {
                var last = window.end().atZone(ZONE).toLocalDate();
                for (var day = window.start().atZone(ZONE).toLocalDate().minusDays(1);
                        !day.isAfter(last);
                        day = day.plusDays(1)) {
                    for (var time : plan.times().stream().sorted().toList()) {
                        var start = day.atTime(time).atZone(ZONE).toInstant();
                        if (!start.isBefore(anchor)) intersect(output, window, start, duration);
                    }
                }
            }
        }
        return List.copyOf(output);
    }

    private static void intersect(
            List<ObservationWindowVo> output,
            ObservationWindowVo window,
            Instant trigger,
            int duration) {
        Instant start = trigger.isBefore(window.start()) ? window.start() : trigger;
        Instant end = trigger.plusSeconds(duration);
        if (end.isAfter(window.end())) end = window.end();
        if (!start.isBefore(end)) return;
        if (!output.isEmpty() && !output.getLast().end().isBefore(start)) {
            var last = output.getLast();
            if (end.isAfter(last.end()))
                output.set(output.size() - 1, new ObservationWindowVo(last.start(), end));
        } else output.add(new ObservationWindowVo(start, end));
    }

    static List<ObservationWindowVo> windows(
            TaskConfigDto.Schedule plan, Instant from, Instant until) {
        var segments = new ArrayList<ObservationWindowVo>();
        if (plan.shifts().isEmpty()) segments.add(new ObservationWindowVo(from, until));
        else {
            var last = until.atZone(ZONE).toLocalDate();
            for (var day = from.atZone(ZONE).toLocalDate().minusDays(1);
                    !day.isAfter(last);
                    day = day.plusDays(1)) {
                for (var shift : plan.shifts()) {
                    if (!shift.days().contains(day.getDayOfWeek().getValue())) continue;
                    var start = day.atTime(shift.start()).atZone(ZONE).toInstant();
                    var end =
                            (shift.end().isAfter(shift.start()) ? day : day.plusDays(1))
                                    .atTime(shift.end())
                                    .atZone(ZONE)
                                    .toInstant();
                    var clipped =
                            new ObservationWindowVo(
                                    start.isBefore(from) ? from : start,
                                    end.isAfter(until) ? until : end);
                    if (clipped.start().isBefore(clipped.end())) segments.add(clipped);
                }
            }
        }
        segments.sort(Comparator.comparing(ObservationWindowVo::start));
        var merged = new ArrayList<ObservationWindowVo>();
        for (var span : segments) {
            if (merged.isEmpty() || merged.getLast().end().isBefore(span.start())) merged.add(span);
            else if (span.end().isAfter(merged.getLast().end()))
                merged.set(
                        merged.size() - 1,
                        new ObservationWindowVo(merged.getLast().start(), span.end()));
        }
        for (var stop : plan.shutdowns()) {
            var start = stop.start().atZone(ZONE).toInstant();
            var end = stop.end().atZone(ZONE).toInstant();
            var remaining = new ArrayList<ObservationWindowVo>();
            for (var span : merged) {
                if (!start.isBefore(span.end()) || !end.isAfter(span.start())) remaining.add(span);
                else {
                    if (start.isAfter(span.start()))
                        remaining.add(new ObservationWindowVo(span.start(), start));
                    if (end.isBefore(span.end()))
                        remaining.add(new ObservationWindowVo(end, span.end()));
                }
            }
            merged = remaining;
        }
        return List.copyOf(merged);
    }
}
