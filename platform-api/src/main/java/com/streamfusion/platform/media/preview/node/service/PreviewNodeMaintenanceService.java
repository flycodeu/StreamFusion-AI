package com.streamfusion.platform.media.preview.node.service;

import com.streamfusion.platform.audit.pojo.dto.AuditContextDto;
import com.streamfusion.platform.audit.service.AuditService;
import com.streamfusion.platform.media.preview.PreviewDeadline;
import com.streamfusion.platform.media.preview.PreviewFailure;
import com.streamfusion.platform.media.preview.control.PreviewBudget;
import com.streamfusion.platform.media.preview.control.PreviewMaintenance;
import com.streamfusion.platform.media.preview.node.repository.PreviewNodeRepository;
import com.streamfusion.platform.media.preview.node.repository.PreviewReservationLedger;
import java.time.Duration;
import java.util.Map;
import java.util.Set;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

/** Platform grants maintenance only after both the durable reservations and node are empty. */
@Service
@RequiredArgsConstructor
public class PreviewNodeMaintenanceService {
    private final PreviewNodeAdministration administration;
    private final PreviewNodeRepository repository;
    private final PreviewReservationLedger ledger;
    private final PreviewNodeManager manager;
    private final AuditService audit;

    public record Input(String action, String permitId, long version) {}

    public PreviewMaintenance.State inspect(String id) {
        administration.reader();
        var node = remote(id);
        try (var client = manager.client(node.connection())) {
            return client.get(
                    "maintenance",
                    PreviewMaintenance.State.class,
                    PreviewDeadline.after(Duration.ofSeconds(4)));
        }
    }

    public PreviewMaintenance.State apply(String id, Input input, AuditContextDto context) {
        long actor = administration.administrator();
        if (input == null
                || input.action() == null
                || !Set.of("PREPARE", "RELEASE").contains(input.action()))
            throw new PreviewFailure("MAINTENANCE_COMMAND_INVALID");
        PreviewNodeRepository.Node node;
        synchronized (manager) {
            node = remote(id);
            if (!node.mode().equals("DRAINING") || node.version() != input.version())
                throw new PreviewFailure("NODE_DRAIN_REQUIRED");
            manager.beginMaintenance(id);
        }
        try {
            if (ledger.hasUnresolvedOperations(id)
                    || !ledger.usage(id).equals(PreviewBudget.Usage.empty())) {
                throw new PreviewFailure("NODE_DRAIN_REQUIRED");
            }
            var snapshot = manager.inspect(node, PreviewDeadline.after(Duration.ofSeconds(4)));
            if (!node.configVersion().equals(snapshot.configVersion()))
                throw new PreviewFailure("NODE_CONFIGURATION_CHANGED");
            administration.administrator();
            try (var client = manager.client(node.connection())) {
                var result =
                        client.maintain(
                                new PreviewMaintenance.Command(
                                        1,
                                        id,
                                        snapshot.bootId(),
                                        snapshot.configVersion(),
                                        input.action(),
                                        input.permitId(),
                                        null,
                                        System.currentTimeMillis() + 10000),
                                PreviewDeadline.after(Duration.ofSeconds(10)));
                audit.record(
                        actor,
                        "PREVIEW_NODE",
                        null,
                        "PREVIEW_MAINTENANCE_" + input.action(),
                        "SUCCESS",
                        null,
                        context,
                        Map.of(
                                "code",
                                id,
                                "mode",
                                result.state(),
                                "version",
                                Long.toString(node.version())));
                return result;
            }
        } finally {
            manager.invalidate(id);
            manager.endMaintenance(id);
        }
    }

    private PreviewNodeRepository.Node remote(String id) {
        var node = repository.node(id);
        if (node == null || node.connection() == null)
            throw new PreviewFailure("REMOTE_NODE_REQUIRED");
        return node;
    }
}
