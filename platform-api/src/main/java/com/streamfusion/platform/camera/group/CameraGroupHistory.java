package com.streamfusion.platform.camera.group;

import com.streamfusion.platform.camera.group.mapper.CameraGroupHistoryMapper;
import com.streamfusion.platform.camera.group.mapper.CameraGroupHistoryMapper.Subject;
import com.streamfusion.platform.common.util.PlatformTime;
import java.time.Clock;
import java.time.LocalDateTime;
import java.util.ArrayDeque;
import java.util.List;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

@Service
@RequiredArgsConstructor
public class CameraGroupHistory {
    private final CameraGroupHistoryMapper history;
    private final Clock clock;

    public void placeDevice(long device, long group) {
        history.append(Subject.DEVICE, device, group, PlatformTime.nowMicros(clock));
    }

    public void placeGroup(long group, Long parent) {
        history.append(Subject.GROUP, group, parent, PlatformTime.nowMicros(clock));
    }

    /** Return a complete path from root to direct group at the observation time. */
    public List<Long> pathAt(long device, LocalDateTime observedAt) {
        var placement = history.at(Subject.DEVICE, device, observedAt);
        if (placement == null) return List.of();
        var path = new ArrayDeque<Long>();
        Long group = placement.targetId();
        while (group != null) {
            if (path.size() >= CameraGroupTree.MAX_DEPTH || path.contains(group)) return List.of();
            var link = history.at(Subject.GROUP, group, observedAt);
            if (link == null) return List.of();
            path.addFirst(group);
            group = link.targetId();
        }
        return List.copyOf(path);
    }
}
