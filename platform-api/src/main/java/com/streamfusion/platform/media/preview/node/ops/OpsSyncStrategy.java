package com.streamfusion.platform.media.preview.node.ops;

import com.streamfusion.platform.media.preview.PreviewFailure;
import com.streamfusion.platform.media.preview.control.PreviewBudget;
import com.streamfusion.platform.media.preview.node.repository.PreviewNodeRepository;
import com.streamfusion.platform.media.preview.node.zlm.ZlmDirectConnection;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.function.BiConsumer;

/**
 * Strategy contract isolating managed preview node vs. direct ZLM Ops handoff validation,
 * persistence, and credential cleanup.
 */
interface OpsSyncStrategy {
    record Candidate(
            OpsNodeSource source,
            String configVersion,
            String name,
            PreviewBudget limit,
            boolean credentialChanged,
            OpsPreviewCatalog.Prepared managed,
            ZlmDirectConnection zlm,
            String installPath) {}

    boolean supports(PreviewNodeRepository.Node node);

    Candidate prepare(
            PreviewNodeRepository.Node node,
            PreviewOpsSynchronization.Input input,
            BiConsumer<PreviewNodeRepository.Node, OpsNodeSource> selectedVerifier);

    default void beforeCommit(Candidate candidate) {}

    void commit(
            String id,
            Candidate candidate,
            PreviewOpsSynchronization.Input input,
            PreviewOpsSynchronization.Review review);

    void afterCommit(PreviewNodeRepository.Node node, Candidate candidate);

    void discard(Candidate candidate);

    String currentName(PreviewNodeRepository.Node node);

    String currentInstallPath(PreviewNodeRepository.Node node);

    static boolean sameSecret(Path a, Path b) {
        try {
            if (Files.size(a) > 512 || Files.size(b) > 512) return false;
            return MessageDigest.isEqual(
                    Files.readString(a).strip().getBytes(StandardCharsets.US_ASCII),
                    Files.readString(b).strip().getBytes(StandardCharsets.US_ASCII));
        } catch (Exception invalid) {
            throw new PreviewFailure("NODE_TOKEN_INVALID");
        }
    }

    static String sha256Hex(String value) {
        try {
            return HexFormat.of()
                    .formatHex(
                            MessageDigest.getInstance("SHA-256")
                                    .digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException unavailable) {
            throw new IllegalStateException(unavailable);
        }
    }
}
