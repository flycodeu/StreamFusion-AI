package com.streamfusion.platform.algorithm.task.service.impl;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.fasterxml.jackson.databind.JsonNode;
import com.streamfusion.platform.algorithm.task.config.AlgorithmNodeProperties;
import com.streamfusion.platform.algorithm.task.mapper.AlgorithmNodeMapper;
import com.streamfusion.platform.algorithm.task.mapper.TaskAssignmentMapper;
import com.streamfusion.platform.algorithm.task.pojo.dto.NodeRegistrationDto;
import com.streamfusion.platform.algorithm.task.pojo.entity.AlgorithmNodeEntity;
import com.streamfusion.platform.algorithm.task.pojo.vo.NodeWatchVo;
import com.streamfusion.platform.algorithm.task.pojo.vo.TaskNodeOptionVo;
import com.streamfusion.platform.common.exception.BusinessException;
import com.streamfusion.platform.common.exception.ErrorCode;
import com.streamfusion.platform.common.util.PlatformTime;
import java.time.Clock;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

@Component
@RequiredArgsConstructor
public class NodeDirectory {
    private final TaskDocuments docs;
    private final Clock clock;
    private final AlgorithmNodeMapper nodeMapper;
    private final TaskAssignmentMapper assignmentMapper;

    private final AlgorithmNodeProperties settings;
    private final Map<String, Object> watching = new ConcurrentHashMap<>();

    record Member(String id, String instance, Map<String, String> scenarios) {}

    @Transactional
    public void register(String node, NodeRegistrationDto input) {
        if (!input.taskSpecVersions().contains("2.1")) throw TaskRules.invalid("taskSpecVersions");
        var now = PlatformTime.nowMicros(clock);
        var instances = nodeMapper.lockNode(node);
        String instance = input.instanceId().toString();
        String caps = docs.encode(input.scenarios());
        var registration = new AlgorithmNodeEntity();
        registration.setNodeId(node);
        registration.setInstanceId(instance);
        registration.setName(input.name());
        registration.setScenarioCodes(caps);
        registration.setLastHeartbeatAt(now);
        if (instances.isEmpty()) {
            nodeMapper.insert(registration);
        } else {
            var previous = instances.getFirst();
            if (!previous.getInstanceId().equals(instance)
                    && (previous.getLastHeartbeatAt().plusMinutes(5).isAfter(now)
                            || assignmentMapper.liveGrants(node, previous.getInstanceId(), now)
                                    > 0)) throw BusinessException.error(ErrorCode.CONFLICT);
            nodeMapper.updateById(registration);
        }
    }

    List<TaskNodeOptionVo> options() {
        return nodeMapper
                .selectList(
                        Wrappers.<AlgorithmNodeEntity>lambdaQuery()
                                .orderByAsc(
                                        AlgorithmNodeEntity::getName,
                                        AlgorithmNodeEntity::getNodeId))
                .stream()
                .map(
                        n ->
                                new TaskNodeOptionVo(
                                        n.getNodeId(),
                                        n.getName(),
                                        n.getLastHeartbeatAt()
                                                .isAfter(
                                                        PlatformTime.nowMicros(clock)
                                                                .minusSeconds(45))))
                .filter(n -> settings.getNodeTokens().containsKey(n.id()))
                .toList();
    }

    private Member member(AlgorithmNodeEntity row) {
        var caps = new HashMap<String, String>();
        docs.read(row.getScenarioCodes(), JsonNode.class)
                .properties()
                .forEach(e -> caps.put(e.getKey(), e.getValue().asText()));
        return new Member(row.getNodeId(), row.getInstanceId(), caps);
    }

    Optional<Member> select(String target, Map<String, String> needed) {
        return nodeMapper
                .candidates(PlatformTime.nowMicros(clock).minusSeconds(45), target)
                .stream()
                .map(this::member)
                .filter(
                        n ->
                                settings.getNodeTokens().containsKey(n.id())
                                        && needed.entrySet().stream()
                                                .allMatch(
                                                        e ->
                                                                e.getValue()
                                                                                .equals(
                                                                                        n.scenarios()
                                                                                                .get(
                                                                                                        e
                                                                                                                .getKey()))
                                                                        || ("standard-1"
                                                                                        .equals(
                                                                                                e
                                                                                                        .getValue())
                                                                                && "standard-2"
                                                                                        .equals(
                                                                                                n.scenarios()
                                                                                                        .get(
                                                                                                                e
                                                                                                                        .getKey())))))
                .findFirst();
    }

    long revision(String node, UUID instance) {
        return TaskLookupService.one(nodeMapper.revisions(node, instance.toString()));
    }

    void changed(String node) {
        nodeMapper.advanceRevision(node);
        TransactionSynchronizationManager.registerSynchronization(
                new TransactionSynchronization() {
                    @Override
                    public void afterCommit() {
                        Object waiter = watching.get(node);
                        if (waiter != null)
                            synchronized (waiter) {
                                waiter.notifyAll();
                            }
                    }
                });
    }

    public NodeWatchVo watch(String node, UUID instance, long since, int seconds)
            throws InterruptedException {
        Object waiter = new Object();
        if (watching.putIfAbsent(node, waiter) != null)
            throw BusinessException.error(ErrorCode.CONFLICT);
        try {
            synchronized (waiter) {
                long current = revision(node, instance);
                if (current == since && seconds > 0) waiter.wait(seconds * 1000L);
                current = revision(node, instance);
                return new NodeWatchVo(current != since, current);
            }
        } finally {
            watching.remove(node, waiter);
        }
    }
}
