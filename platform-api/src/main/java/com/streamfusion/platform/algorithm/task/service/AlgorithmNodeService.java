package com.streamfusion.platform.algorithm.task.service;

import com.streamfusion.platform.algorithm.task.pojo.dto.NodeDetectionDto;
import com.streamfusion.platform.algorithm.task.pojo.dto.NodeReceiptDto;
import com.streamfusion.platform.algorithm.task.pojo.dto.NodeRegistrationDto;
import com.streamfusion.platform.algorithm.task.pojo.dto.NodeSourceHealthDto;
import com.streamfusion.platform.algorithm.task.pojo.dto.NodeSyncDto;
import com.streamfusion.platform.algorithm.task.pojo.vo.NodeInventoryVo;
import com.streamfusion.platform.algorithm.task.pojo.vo.NodeReceiptVo;
import com.streamfusion.platform.algorithm.task.pojo.vo.NodeStreamVo;
import com.streamfusion.platform.algorithm.task.pojo.vo.NodeWatchVo;
import com.streamfusion.platform.algorithm.task.pojo.vo.TaskSpecSnapshotVo;
import com.streamfusion.platform.common.response.R;
import java.util.List;
import java.util.UUID;
import org.springframework.web.context.request.async.DeferredResult;

public interface AlgorithmNodeService {
    void register(String node, NodeRegistrationDto input);

    void offline(String node, UUID instance);

    NodeInventoryVo sync(String node, NodeSyncDto input);

    DeferredResult<R<NodeWatchVo>> watch(String node, UUID instance, long revision, int seconds);

    TaskSpecSnapshotVo snapshot(String node, UUID instance, long id, long version);

    NodeStreamVo stream(String node, UUID instance, long id, long version);

    NodeReceiptVo report(String node, UUID instance, long id, long version, NodeReceiptDto receipt);

    List<String> sourceHealth(String node, UUID instance, NodeSourceHealthDto request);

    void event(String node, UUID instance, NodeDetectionDto event);
}
