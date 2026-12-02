package com.streamfusion.platform.storage.tasks.vo;

import com.streamfusion.platform.storage.support.StorageJson;
import com.streamfusion.platform.storage.tasks.entity.StorageTask;
import java.util.*;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

/** Public projection for queued tasks and synchronous object writes. */
@Component
@RequiredArgsConstructor
public class StorageTaskViews {
    private final StorageJson json;

    public Map<String, Object> task(StorageTask row) {
        var view = new LinkedHashMap<String, Object>();
        view.put("taskId", row.getId().toString());
        view.put("runId", row.getRunId().toString());
        view.put("instanceId", row.getInstanceId().toString());
        view.put("scopeId", row.getScopeId() == null ? null : row.getScopeId().toString());
        view.put("type", row.getType());
        view.put("status", row.getStatus());
        view.put("phase", row.getPhase());
        view.put("version", row.getVersion().toString());
        view.put("cancelRequested", row.getCancelRequested());
        view.put("traceId", row.getTraceId());
        view.put("acceptedAt", row.getCreatedAt());
        view.put("startedAt", row.getStartedAt());
        view.put("finishedAt", row.getFinishedAt());
        view.put("result", json.read(row.getResultJson()));
        return view;
    }
}
