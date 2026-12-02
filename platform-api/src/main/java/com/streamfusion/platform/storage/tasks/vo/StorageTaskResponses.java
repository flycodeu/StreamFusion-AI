package com.streamfusion.platform.storage.tasks.vo;

import com.streamfusion.platform.common.response.R;
import java.net.URI;
import java.util.Map;
import org.springframework.http.ResponseEntity;

public final class StorageTaskResponses {
    private StorageTaskResponses() {}

    public static ResponseEntity<R<?>> accepted(Map<String, Object> receipt) {
        return ResponseEntity.accepted()
                .location(URI.create("/storage/tasks/" + receipt.get("taskId")))
                .body(R.success(receipt));
    }
}
