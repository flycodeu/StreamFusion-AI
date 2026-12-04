package com.streamfusion.platform.algorithm.task.service.impl;

import com.streamfusion.platform.algorithm.catalog.pojo.ScenarioParameters.HitRule;
import com.streamfusion.platform.algorithm.task.pojo.dto.TaskConfigDto;
import com.streamfusion.platform.algorithm.task.pojo.dto.TaskConfigDto.Point;
import com.streamfusion.platform.algorithm.task.pojo.dto.TaskConfigDto.Region;
import com.streamfusion.platform.algorithm.task.pojo.dto.TaskConfigDto.RegionMode;
import com.streamfusion.platform.algorithm.task.pojo.dto.TaskConfigDto.Sampling;
import com.streamfusion.platform.algorithm.task.pojo.dto.TaskConfigDto.Schedule;
import com.streamfusion.platform.common.exception.BusinessException;
import com.streamfusion.platform.common.exception.ErrorCode;
import com.streamfusion.platform.common.exception.details.ValidationDetails;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.stream.Stream;

final class TaskRules {
    private TaskRules() {}

    static BusinessException invalid(String field) {
        return BusinessException.error(
                ErrorCode.VALIDATION_ERROR,
                new ValidationDetails(List.of(ValidationDetails.FieldError.invalid(field))));
    }

    static void validate(TaskConfigDto c) {
        var ids = new HashSet<String>();
        for (var binding : c.scenarios()) {
            if (!ids.add(binding.taskScenarioId())) throw invalid("taskScenarioId");
            if ((binding.regionMode() == RegionMode.CUSTOM) != !binding.regions().isEmpty())
                throw invalid("regions");
            if ((binding.hitRule() == HitRule.OVERLAP) != (binding.overlapFraction() != null))
                throw invalid("overlapFraction");
            sampling(binding.sampling() == null ? c.sampling() : binding.sampling());
        }
        sampling(c.sampling());
        var shapes =
                Stream.concat(
                                c.defaultRegions().stream(),
                                c.scenarios().stream().flatMap(b -> b.regions().stream()))
                        .toList();
        if (!shapes.isEmpty() && c.referenceFrame() == null) throw invalid("referenceFrame");
        if (c.referenceFrame() != null
                && (!c.cameraId().equals(c.referenceFrame().cameraId())
                        || !Objects.equals(
                                c.streamProfileId(), c.referenceFrame().streamProfileId())))
            throw invalid("referenceFrame");
        shapes.forEach(r -> polygon(r.points()));
        schedule(c.schedule());
    }

    private static void sampling(Sampling s) {
        if (!Double.isFinite(s.fps()) || s.fps() > 60) throw invalid("sampling");
    }

    private static void schedule(Schedule s) {
        var periodic = s.intervalSeconds() != null;
        var timed = !s.times().isEmpty();
        var seconds = s.observeSeconds() != null;
        var frames = s.observeFrames() != null;
        boolean valid =
                switch (s.mode()) {
                    case CONTINUOUS ->
                            !periodic
                                    && !timed
                                    && !seconds
                                    && !frames
                                    && s.timeoutSeconds() == null;
                    case PATROL ->
                            periodic
                                    && !timed
                                    && seconds
                                    && !frames
                                    && s.timeoutSeconds() != null
                                    && s.observeSeconds() < s.intervalSeconds();
                    case INTERVAL ->
                            periodic != timed
                                    && seconds != frames
                                    && s.timeoutSeconds() != null
                                    && (!periodic
                                            || !seconds
                                            || s.observeSeconds() <= s.intervalSeconds());
                };
        if (!valid || new HashSet<>(s.times()).size() != s.times().size())
            throw invalid("schedule");
        if (s.shifts().stream()
                .anyMatch(
                        w ->
                                w.start().equals(w.end())
                                        || new HashSet<>(w.days()).size() != w.days().size()))
            throw invalid("shifts");
        if (s.shutdowns().stream().anyMatch(w -> !w.end().isAfter(w.start())))
            throw invalid("shutdowns");
    }

    static void polygon(List<Point> vertices) {
        int n = vertices.size();
        if (new HashSet<>(vertices).size() != n) throw invalid("regions");
        for (int i = 0; i < n; i++) {
            var a = vertices.get(i);
            var b = vertices.get((i + 1) % n);
            for (int j = i + 2; j < n; j++) {
                if (i == 0 && j == n - 1) continue;
                var c = vertices.get(j);
                var d = vertices.get((j + 1) % n);
                if (intersects(a, b, c, d)) throw invalid("regions");
            }
        }
        double area = signedArea(vertices);
        if (!Double.isFinite(area) || Math.abs(area) < 0.000001) throw invalid("regions");
    }

    static List<Region> clockwise(List<Region> regions) {
        return regions.stream()
                .map(
                        region -> {
                            var points = region.points();
                            return signedArea(points) < 0
                                    ? new Region(region.type(), points.reversed())
                                    : region;
                        })
                .toList();
    }

    private static double signedArea(List<Point> points) {
        double area = 0;
        for (int i = 0; i < points.size(); i++) {
            var a = points.get(i);
            var b = points.get((i + 1) % points.size());
            area += a.x() * b.y() - b.x() * a.y();
        }
        return area / 2;
    }

    private static double turn(Point a, Point b, Point p) {
        return (b.x() - a.x()) * (p.y() - a.y()) - (b.y() - a.y()) * (p.x() - a.x());
    }

    private static boolean intersects(Point a, Point b, Point c, Point d) {
        if (Math.min(a.x(), b.x()) > Math.max(c.x(), d.x())
                || Math.min(c.x(), d.x()) > Math.max(a.x(), b.x())
                || Math.min(a.y(), b.y()) > Math.max(c.y(), d.y())
                || Math.min(c.y(), d.y()) > Math.max(a.y(), b.y())) return false;
        return turn(a, b, c) * turn(a, b, d) <= 0 && turn(c, d, a) * turn(c, d, b) <= 0;
    }
}
