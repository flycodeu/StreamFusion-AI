package com.streamfusion.platform.media.preview.node.zlm;

import com.streamfusion.platform.media.preview.PreviewDeadline;
import com.streamfusion.platform.media.preview.PreviewFailure;
import com.streamfusion.platform.media.preview.control.PreviewBudget;
import com.streamfusion.platform.media.preview.node.repository.PreviewNodeRepository;
import java.net.URI;
import java.nio.file.Path;
import java.time.Duration;

/** Input, budget, state, and readiness guards for dedicated ZLM instances. */
final class ZlmDirectValidator {
    private final PreviewNodeRepository repository;
    private final ZlmDirectGateway gateway;

    ZlmDirectValidator(PreviewNodeRepository repository, ZlmDirectGateway gateway) {
        this.repository = repository;
        this.gateway = gateway;
    }

    PreviewNodeRepository.Node requireNode(String id) {
        var node = repository.node(id);
        if (node == null || node.zlm() == null) throw new PreviewFailure("NODE_NOT_REGISTERED");
        return node;
    }

    void requireIdle(PreviewNodeRepository.Node node, long version) {
        if (node.version() != version
                || "REMOTE".equals(node.mode())
                || repository.hasOwnership(node.nodeId()))
            throw new PreviewFailure("NODE_DRAIN_REQUIRED");
    }

    void requireReady(ZlmDirectConnection connection) {
        var deadline = PreviewDeadline.after(Duration.ofSeconds(5));
        gateway.requireReady(connection, deadline);
        gateway.version(connection, deadline);
    }

    void requirePolicy(int priority, PreviewBudget budget) {
        if (priority < 0 || priority > 10000 || budget == null || budget.maxTranscodes() != 0)
            throw new PreviewFailure("NODE_BUDGET_MISMATCH");
    }

    String requireSecret(String value) {
        if (value == null
                || value.isEmpty()
                || value.length() > 256
                || !value.equals(value.strip()))
            throw new PreviewFailure("ZLM_REGISTRATION_INVALID");
        for (int i = 0; i < value.length(); i++)
            if (value.charAt(i) < 32 || value.charAt(i) > 126)
                throw new PreviewFailure("ZLM_REGISTRATION_INVALID");
        return value;
    }

    String normalizeInstallPath(String value) {
        if (value == null) return null;
        String path = value.strip();
        if (path.isEmpty()) return null;
        if (path.length() > 512 || path.codePoints().anyMatch(Character::isISOControl))
            throw new PreviewFailure("ZLM_REGISTRATION_INVALID");
        return path;
    }

    ZlmDirectConnection connection(
            String id, String name, String host, int port, String mediaAddress, Path file) {
        try {
            String media = mediaAddress == null || mediaAddress.isBlank() ? host : mediaAddress;
            return new ZlmDirectConnection(
                    id, name, URI.create("http://" + host + ":" + port), file, media);
        } catch (RuntimeException invalid) {
            throw new PreviewFailure("ZLM_REGISTRATION_INVALID");
        }
    }
}
