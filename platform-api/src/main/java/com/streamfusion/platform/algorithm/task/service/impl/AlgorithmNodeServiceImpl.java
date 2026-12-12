package com.streamfusion.platform.algorithm.task.service.impl;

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
import com.streamfusion.platform.algorithm.task.service.AlgorithmNodeService;
import com.streamfusion.platform.common.response.R;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.web.context.request.async.DeferredResult;

@Service
@RequiredArgsConstructor
public class AlgorithmNodeServiceImpl implements AlgorithmNodeService {
    private final NodeDirectory directory;
    private final NodeTaskService tasks;
    private final TaskAssignments assignments;
    private final NodeTaskResults results;
    private final NodeStreamAccess streams;
    private final Map<String, Long> scanPositions = new ConcurrentHashMap<>();
    private final Set<String> reconciling = ConcurrentHashMap.newKeySet();

    @Override
    public void register(String node, NodeRegistrationDto input) {
        directory.register(node, input);
    }

    @Override
    public void offline(String node, UUID instance) {
        directory.offline(node, instance);
    }

    @Override
    public NodeInventoryVo sync(String node, NodeSyncDto input) {
        tasks.heartbeat(node, input.instanceId());
        if (input.afterId() == 0 && reconciling.add(node)) {
            try {
                long cursor = scanPositions.getOrDefault(node, 0L);
                long next = assignments.reconcile(cursor);
                scanPositions.put(node, next);
            } finally {
                reconciling.remove(node);
            }
        }
        return tasks.inventory(node, input);
    }

    @Override
    public DeferredResult<R<NodeWatchVo>> watch(
            String node, UUID instance, long revision, int seconds) {
        return directory.watchAsync(node, instance, revision, seconds);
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
    public List<String> sourceHealth(String node, UUID instance, NodeSourceHealthDto request) {
        return tasks.sourceHealth(node, instance, request);
    }

    @Override
    public void event(String node, UUID instance, NodeDetectionDto event) {
        results.record(node, instance, event);
    }
}
