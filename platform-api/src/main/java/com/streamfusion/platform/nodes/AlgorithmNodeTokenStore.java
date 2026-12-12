package com.streamfusion.platform.nodes;

import com.streamfusion.platform.algorithm.task.config.AlgorithmNodeProperties;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.HexFormat;
import java.util.LinkedHashSet;
import java.util.Set;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

/** Resolves and generates per-node access credentials backed by profile records or properties. */
@Service
@RequiredArgsConstructor
public class AlgorithmNodeTokenStore {
    private static final SecureRandom RANDOM = new SecureRandom();
    private static final HexFormat HEX = HexFormat.of();

    private final JdbcTemplate db;
    private final AlgorithmNodeProperties properties;

    public record GeneratedToken(String rawToken, String tokenHash, String tokenHint) {}

    public GeneratedToken generate() {
        byte[] bytes = new byte[32];
        RANDOM.nextBytes(bytes);
        String raw = "sf_node_" + Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
        return new GeneratedToken(raw, sha256Hex(raw), mask(raw));
    }

    public boolean matches(String nodeId, String rawToken) {
        if (nodeId == null || rawToken == null || rawToken.isBlank()) {
            return false;
        }
        var rows =
                db.query(
                        "SELECT node_id, access_token_hash FROM algo_node_profile WHERE node_id=?",
                        (rs, i) ->
                                new String[] {
                                    rs.getString("node_id"), rs.getString("access_token_hash")
                                },
                        nodeId);
        if (!rows.isEmpty()) {
            String storedNodeId = rows.getFirst()[0];
            String storedHash = rows.getFirst()[1];
            if (!nodeId.equals(storedNodeId)) {
                return false;
            }
            if (storedHash != null) {
                String actualHash = sha256Hex(rawToken);
                return MessageDigest.isEqual(
                        storedHash.getBytes(StandardCharsets.UTF_8),
                        actualHash.getBytes(StandardCharsets.UTF_8));
            }
        }
        String fallback = properties.getNodeTokens().get(nodeId);
        if (fallback == null) {
            return false;
        }
        return MessageDigest.isEqual(
                fallback.getBytes(StandardCharsets.UTF_8),
                rawToken.getBytes(StandardCharsets.UTF_8));
    }

    public boolean hasProfileToken(String nodeId) {
        if (nodeId == null || nodeId.isBlank()) {
            return false;
        }
        var rows =
                db.queryForList(
                        "SELECT node_id FROM algo_node_profile WHERE node_id=? AND access_token_hash IS NOT NULL",
                        String.class,
                        nodeId);
        return !rows.isEmpty() && nodeId.equals(rows.getFirst());
    }

    public boolean isCredentialedStreamAllowed(String nodeId) {
        if (nodeId == null || nodeId.isBlank()) {
            return false;
        }
        var rows =
                db.query(
                        "SELECT node_id, allow_credentialed_stream FROM algo_node_profile WHERE node_id=?",
                        (rs, i) ->
                                new Object[] {
                                    rs.getString("node_id"),
                                    rs.getBoolean("allow_credentialed_stream")
                                },
                        nodeId);
        for (var row : rows) {
            if (nodeId.equals(row[0])) {
                return properties.allowsCredentialedStream(nodeId, (Boolean) row[1]);
            }
        }
        return properties.allowsCredentialedStream(nodeId, null);
    }

    public boolean isAuthorizedNode(String nodeId) {
        if (nodeId == null || nodeId.isBlank()) {
            return false;
        }
        return properties.getNodeTokens().containsKey(nodeId) || hasProfileToken(nodeId);
    }

    public Set<String> authorizedProfileNodeIds() {
        return new LinkedHashSet<>(
                db.queryForList(
                        "SELECT node_id FROM algo_node_profile WHERE access_token_hash IS NOT NULL",
                        String.class));
    }

    static String sha256Hex(String value) {
        try {
            byte[] digest =
                    MessageDigest.getInstance("SHA-256")
                            .digest(value.getBytes(StandardCharsets.UTF_8));
            return HEX.formatHex(digest);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 unavailable", e);
        }
    }

    static String mask(String raw) {
        if (raw.length() <= 16) {
            return raw.substring(0, Math.min(4, raw.length())) + "...";
        }
        return raw.substring(0, 12) + "..." + raw.substring(raw.length() - 4);
    }
}
