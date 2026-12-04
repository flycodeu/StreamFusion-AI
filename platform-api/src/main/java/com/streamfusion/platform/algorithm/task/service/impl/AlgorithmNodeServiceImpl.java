package com.streamfusion.platform.algorithm.task.service.impl;

import com.streamfusion.platform.algorithm.task.pojo.dto.NodeDetectionDto;
import com.streamfusion.platform.algorithm.task.pojo.dto.NodeReceiptDto;
import com.streamfusion.platform.algorithm.task.pojo.dto.NodeRegistrationDto;
import com.streamfusion.platform.algorithm.task.pojo.dto.NodeSyncDto;
import com.streamfusion.platform.algorithm.task.pojo.vo.NodeInventoryVo;
import com.streamfusion.platform.algorithm.task.pojo.vo.NodeReceiptVo;
import com.streamfusion.platform.algorithm.task.pojo.vo.NodeStreamVo;
import com.streamfusion.platform.algorithm.task.pojo.vo.NodeWatchVo;
import com.streamfusion.platform.algorithm.task.pojo.vo.TaskSpecSnapshotVo;
import com.streamfusion.platform.algorithm.task.service.AlgorithmNodeService;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

@Service
@RequiredArgsConstructor
public class AlgorithmNodeServiceImpl implements AlgorithmNodeService {
    private final NodeDirectory directory;
    private final NodeTaskService tasks;
    private final TaskAssignments assignments;
    private final NodeTaskResults results;
    private final NodeStreamAccess streams;
    private final Map<String, Long> scanPositions = new ConcurrentHashMap<>();

    @Override
    public void register(String node, NodeRegistrationDto input) {
        directory.register(node, input);
    }

    @Override
    public NodeInventoryVo sync(String node, NodeSyncDto input) {
        tasks.heartbeat(node, input.instanceId());
        if (input.afterId() == 0)
            scanPositions.compute(
                    node, (key, cursor) -> assignments.reconcile(cursor == null ? 0 : cursor));
        return tasks.inventory(node, input);
    }

    @Override
    public NodeWatchVo watch(String node, UUID instance, long revision, int seconds)
            throws InterruptedException {
        return directory.watch(node, instance, revision, seconds);
    }

    @Override
    public TaskSpecSnapshotVo snapshot(String node, UUID instance, long id, long version) {
        return tasks.snapshot(node, instance, id, version);
    }

    @Override
    public NodeStreamVo stream(String node, UUID instance, long id, long version) {
        return streams.resolve(node, instance, id, version);
    }

    @Override
    public NodeReceiptVo report(
            String node, UUID instance, long id, long version, NodeReceiptDto receipt) {
        return tasks.report(node, instance, id, version, receipt);
    }

    @Override
    public void event(String node, UUID instance, NodeDetectionDto event) {
        results.record(node, instance, event);
    }
}
