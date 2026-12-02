package com.streamfusion.platform.storage.tasks.controller;

import com.streamfusion.platform.common.response.R;
import com.streamfusion.platform.common.security.ModuleAccess;
import com.streamfusion.platform.storage.configuration.service.StorageConfigurationService;
import com.streamfusion.platform.storage.support.StorageJson;
import com.streamfusion.platform.storage.tasks.dto.StorageTaskCommand;
import com.streamfusion.platform.storage.tasks.service.StorageTaskService;
import com.streamfusion.platform.storage.tasks.vo.StorageTaskResponses;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/storage")
@ModuleAccess("storage")
@RequiredArgsConstructor
public class StorageTaskController {
    private final StorageTaskService tasks;
    private final StorageConfigurationService configuration;
    private final StorageJson json;

    @PostMapping("/instances/{id}/checks")
    public ResponseEntity<R<?>> check(
            @PathVariable long id, @RequestBody StorageTaskCommand input) {
        return StorageTaskResponses.accepted(tasks.submit(id, "CHECK", input));
    }

    @PostMapping("/instances/{id}/usage-scans")
    public ResponseEntity<R<?>> scan(@PathVariable long id, @RequestBody StorageTaskCommand input) {
        return StorageTaskResponses.accepted(tasks.submit(id, "USAGE_SCAN", input));
    }

    @GetMapping("/instances/{id}/tasks/page")
    public R<?> taskPage(
            @PathVariable long id,
            @RequestParam(defaultValue = "1") int page,
            @RequestParam(defaultValue = "20") int size) {
        configuration.require(id);
        return R.success(tasks.page(id, page, size));
    }

    @GetMapping("/tasks/{id}")
    public R<?> task(@PathVariable long id) {
        return R.success(tasks.detail(id));
    }

    @PostMapping("/tasks/{id}/cancel")
    public ResponseEntity<R<?>> cancel(
            @PathVariable long id, @RequestBody StorageTaskCommand input) {
        return StorageTaskResponses.accepted(tasks.cancel(id, input.version()));
    }

    @PostMapping("/tasks/{id}/resume")
    public ResponseEntity<R<?>> resume(
            @PathVariable long id, @RequestBody StorageTaskCommand input) {
        return StorageTaskResponses.accepted(tasks.resume(id, input.version()));
    }

    @GetMapping("/task-receipts")
    public R<?> receipt(
            @RequestParam String idempotencyKey,
            @RequestParam String action,
            @RequestParam long targetId) {
        return R.success(tasks.receipt(action, idempotencyKey, targetId));
    }

    @GetMapping("/instances/{id}/observations")
    public R<?> observations(@PathVariable long id) {
        return R.success(json.read(configuration.require(id).getObservation()));
    }

    @GetMapping("/instances/{id}/usage")
    public R<?> usage(@PathVariable long id) {
        return R.success(
                java.util.Map.of(
                        "lastComplete",
                        json.read(configuration.require(id).getUsageSnapshot()),
                        "currentRun",
                        tasks.page(id, 1, 1)));
    }
}
