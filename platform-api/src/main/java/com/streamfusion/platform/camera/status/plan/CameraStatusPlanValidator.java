package com.streamfusion.platform.camera.status.plan;

import com.streamfusion.platform.camera.request.CameraRequestKey;
import com.streamfusion.platform.camera.status.CameraStatusLayer;
import com.streamfusion.platform.common.exception.BusinessException;
import com.streamfusion.platform.common.exception.ErrorCode;
import com.streamfusion.platform.common.validation.DecimalInput;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** 校验巡检计划创建参数并构建幂等请求指纹载荷。 */
final class CameraStatusPlanValidator {
    record ValidatedCommand(
            String name,
            long reusedPlanId,
            List<Long> groupIds,
            List<Long> deviceIds,
            Instant requested,
            List<CameraStatusPlanCommand.Selection> selections) {}

    private CameraStatusPlanValidator() {}

    static ValidatedCommand validate(CameraStatusPlanCommand command) {
        if (command == null
                || command.deviceIds() == null
                || command.deviceIds().isEmpty()
                || command.deviceIds().size() > 2000
                || command.intervalMinutes() == null
                || command.intervalMinutes() < 5
                || command.intervalMinutes() > 1440
                || command.durationHours() == null
                || command.durationHours() < 1
                || command.durationHours() > 168
                || command.durationHours() * 60 < command.intervalMinutes()
                || !List.of("POLLING", "PARALLEL").contains(command.effectiveMode())
                || command.effectiveParallelism() < 1
                || command.effectiveParallelism() > 4
                || "POLLING".equals(command.effectiveMode()) && command.effectiveParallelism() != 1
                || (command.effectiveLayer() == CameraStatusLayer.MEDIA || command.includesVideo())
                        && command.effectiveParallelism() != 1)
            throw BusinessException.error(ErrorCode.VALIDATION_ERROR);
        if (command.effectiveLayer() == CameraStatusLayer.UPSTREAM)
            throw BusinessException.error(ErrorCode.VALIDATION_ERROR);
        if (command.includesVideo() && command.effectiveLayer() != CameraStatusLayer.CONTROL)
            throw BusinessException.error(ErrorCode.VALIDATION_ERROR);
        if (command.groupIds() != null
                && (command.groupIds().isEmpty() || command.groupIds().size() > 100))
            throw BusinessException.error(ErrorCode.VALIDATION_ERROR);
        if (command.planId() != null && command.groupIds() != null)
            throw BusinessException.error(ErrorCode.VALIDATION_ERROR);
        String name = null;
        if (command.name() != null) {
            name = command.name().strip();
            if (name.isEmpty()
                    || name.codePointCount(0, name.length()) > 80
                    || name.codePoints().anyMatch(Character::isISOControl))
                throw BusinessException.error(ErrorCode.VALIDATION_ERROR);
        }
        long reusedPlanId =
                command.planId() == null ? 0L : DecimalInput.id(command.planId(), "planId");
        var groupIds =
                command.groupIds() == null
                        ? List.<Long>of()
                        : command.groupIds().stream()
                                .map(id -> DecimalInput.id(id, "groupId"))
                                .distinct()
                                .sorted()
                                .toList();
        var deviceIds = CameraStatusPlanTargetsService.parseDeviceIds(command.deviceIds());
        var requested = CameraRequestKey.timestamp(command.clientRequestId());
        var selections = CameraStatusPlanTargetsService.selections(command.targetSelections());
        if (selections.stream()
                .anyMatch(s -> !deviceIds.contains(DecimalInput.id(s.deviceId(), "deviceId"))))
            throw BusinessException.error(ErrorCode.VALIDATION_ERROR);
        return new ValidatedCommand(name, reusedPlanId, groupIds, deviceIds, requested, selections);
    }

    static Map<String, Object> requestFingerprintPayload(
            CameraStatusPlanCommand command, ValidatedCommand validated) {
        Map<String, Object> input =
                Map.of(
                        "deviceIds",
                        validated.deviceIds(),
                        "interval",
                        command.intervalMinutes(),
                        "hours",
                        command.durationHours(),
                        "layer",
                        command.effectiveLayer().name(),
                        "dispatchMode",
                        command.effectiveMode(),
                        "parallelism",
                        command.effectiveParallelism(),
                        "groupIds",
                        validated.groupIds(),
                        "planId",
                        validated.reusedPlanId());
        // Keep the legacy fingerprint unchanged when optional fields are absent.
        if (command.includesVideo()) {
            input = new LinkedHashMap<>(input);
            input.put("checkVideo", true);
        }
        if (!validated.selections().isEmpty()) {
            input = new LinkedHashMap<>(input);
            input.put("targetSelections", validated.selections());
        }
        if (validated.name() != null) {
            input = new LinkedHashMap<>(input);
            input.put("name", validated.name());
        }
        return input;
    }
}
