package com.streamfusion.platform.storage.configuration.controller;

import com.streamfusion.platform.common.response.R;
import com.streamfusion.platform.common.security.ModuleAccess;
import com.streamfusion.platform.storage.configuration.dto.StorageConfigurationCommands;
import com.streamfusion.platform.storage.configuration.service.StorageConfigurationService;
import com.streamfusion.platform.storage.support.StorageRules;
import com.streamfusion.platform.storage.tasks.service.StorageInspectionService;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/storage")
@ModuleAccess("storage")
@RequiredArgsConstructor
public class StorageConnectionController {
    private final StorageConfigurationService configuration;
    private final StorageInspectionService inspection;

    @PostMapping("/connection-tests")
    public R<?> draft(
            @RequestBody StorageConfigurationCommands.Instance input,
            @RequestParam(required = false) Long instanceId) {
        var row = configuration.draft(instanceId, input);
        if (input.scopes() == null || input.scopes().size() != 1) throw StorageRules.invalid();
        var selected = input.scopes().get(0);
        var scope = new com.streamfusion.platform.storage.configuration.entity.StorageScope();
        scope.setId(0L);
        scope.setVersion(0L);
        scope.setBucket(StorageRules.bucket(selected.bucket()));
        scope.setPrefix(StorageRules.prefix(selected.prefix()));
        return R.success(inspection.checkScope(row, scope, "READ_ONLY_DRAFT"));
    }
}
