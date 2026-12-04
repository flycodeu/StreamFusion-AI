package com.streamfusion.platform.algorithm.task.service;

import com.streamfusion.platform.algorithm.task.pojo.dto.NodeDetectionDto;
import com.streamfusion.platform.algorithm.task.pojo.dto.NodeReceiptDto;
import com.streamfusion.platform.algorithm.task.pojo.dto.NodeRegistrationDto;
import com.streamfusion.platform.algorithm.task.pojo.dto.NodeSyncDto;
import com.streamfusion.platform.algorithm.task.pojo.vo.NodeInventoryVo;
import com.streamfusion.platform.algorithm.task.pojo.vo.NodeReceiptVo;
import com.streamfusion.platform.algorithm.task.pojo.vo.NodeStreamVo;
import com.streamfusion.platform.algorithm.task.pojo.vo.NodeWatchVo;
import com.streamfusion.platform.algorithm.task.pojo.vo.TaskSpecSnapshotVo;
import java.util.UUID;

public interface AlgorithmNodeService {
    void register(String node, NodeRegistrationDto input);

    NodeInventoryVo sync(String node, NodeSyncDto input);

    NodeWatchVo watch(String node, UUID instance, long revision, int seconds)
            throws InterruptedException;

    TaskSpecSnapshotVo snapshot(String node, UUID instance, long id, long version);

    NodeStreamVo stream(String node, UUID instance, long id, long version);

    NodeReceiptVo report(String node, UUID instance, long id, long version, NodeReceiptDto receipt);

    void event(String node, UUID instance, NodeDetectionDto event);
}
