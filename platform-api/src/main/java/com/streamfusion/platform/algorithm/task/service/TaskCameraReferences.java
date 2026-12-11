package com.streamfusion.platform.algorithm.task.service;

import com.streamfusion.platform.algorithm.task.mapper.TaskVersionMapper;
import com.streamfusion.platform.common.exception.BusinessException;
import com.streamfusion.platform.common.exception.ErrorCode;
import com.streamfusion.platform.common.exception.details.CameraReferenceDetails;
import com.streamfusion.platform.common.util.PlatformTime;
import java.time.Clock;
import java.util.List;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

/** Checks the sources that an editable, published or leased task still needs. */
@Service
@RequiredArgsConstructor
public class TaskCameraReferences {
    private final TaskVersionMapper versions;
    private final Clock clock;

    public void requireRemovable(List<Long> cameraIds, Long profileId) {
        long count = versions.cameraReferences(cameraIds, profileId, PlatformTime.nowMicros(clock));
        if (count > 0)
            throw BusinessException.error(
                    ErrorCode.CAMERA_REFERENCED,
                    new CameraReferenceDetails(
                            List.of(
                                    new CameraReferenceDetails.Reference(
                                            "ALGORITHM_TASK", count))));
    }
}
