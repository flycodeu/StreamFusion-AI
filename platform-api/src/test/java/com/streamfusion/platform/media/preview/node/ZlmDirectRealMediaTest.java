package com.streamfusion.platform.media.preview.node;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.streamfusion.platform.media.preview.PreviewDeadline;
import com.streamfusion.platform.media.preview.control.PreviewBudget;
import com.streamfusion.platform.media.preview.execution.PreviewExecutor.SourceKey;
import com.streamfusion.platform.media.preview.node.repository.PreviewNodeRepository;
import com.streamfusion.platform.media.preview.node.repository.PreviewReservationLedger;
import com.streamfusion.platform.media.preview.node.service.ZlmDirectExecutor;
import com.streamfusion.platform.media.preview.node.zlm.ZlmDirectConnection;
import com.streamfusion.platform.media.preview.node.zlm.ZlmDirectGateway;
import java.net.URI;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;

class ZlmDirectRealMediaTest {
    @Test
    @EnabledIfEnvironmentVariable(named = "SF_PREVIEW_DIRECT_REAL_MEDIA_TEST", matches = "true")
    void isolatedZlmPullsH264CreatesViewerAndReleasesBothExactStreams() throws Exception {
        var gateway = new ZlmDirectGateway(new ObjectMapper());
        var connection = connection();
        String suffix = UUID.randomUUID().toString().replace("-", "");
        var source = new ZlmDirectGateway.Stream("sf_preview_" + suffix.substring(0, 12), suffix);
        var viewer =
                new ZlmDirectGateway.Stream(
                        source.app(), UUID.randomUUID().toString().replace("-", ""));
        gateway.requireReady(connection, PreviewDeadline.after(Duration.ofSeconds(5)));
        assertThat(gateway.version(connection, PreviewDeadline.after(Duration.ofSeconds(5))))
                .isNotBlank();
        try {
            gateway.open(
                    connection,
                    source,
                    URI.create("rtsp://127.0.0.1:" + rtspPort() + "/fixture/source"),
                    PreviewDeadline.after(Duration.ofSeconds(10)));
            awaitH264(gateway, connection, source);
            gateway.openViewer(
                    connection, source, viewer, PreviewDeadline.after(Duration.ofSeconds(10)));
            awaitH264(gateway, connection, viewer);
        } finally {
            gateway.close(connection, viewer, PreviewDeadline.after(Duration.ofSeconds(10)));
            gateway.close(connection, source, PreviewDeadline.after(Duration.ofSeconds(10)));
        }
        assertThat(gateway.exists(connection, viewer, PreviewDeadline.after(Duration.ofSeconds(5))))
                .isFalse();
        assertThat(gateway.exists(connection, source, PreviewDeadline.after(Duration.ofSeconds(5))))
                .isFalse();
    }

    @Test
    @EnabledIfEnvironmentVariable(named = "SF_PREVIEW_DIRECT_REAL_MEDIA_TEST", matches = "true")
    void twoDirectViewersShareOnePullAndReleaseTheirReservations() throws Exception {
        var connection = connection();
        var data = PreviewTestDatabase.create();
        var sql = new JdbcTemplate(data);
        var repository = new PreviewNodeRepository(sql);
        var ledger =
                new PreviewReservationLedger(
                        sql, repository, new DataSourceTransactionManager(data));
        var executor =
                new ZlmDirectExecutor(repository, new ZlmDirectGateway(new ObjectMapper()), ledger);
        var budget = PreviewBudget.defaults(2, 0);
        repository.registerZlm(connection, budget, 100, "cfg");
        repository.policy(connection.nodeId(), "REMOTE", 100, budget, 0);
        var node = repository.node(connection.nodeId());
        var key = new SourceKey(7L, UUID.randomUUID().toString());
        var codecs = List.of("H264");
        var viewers = List.of(UUID.randomUUID().toString(), UUID.randomUUID().toString());
        try {
            for (String id : viewers) {
                ledger.reserve(id, key, codecs, node, "boot");
                executor.attachSource(
                        id,
                        key,
                        () -> URI.create("rtsp://127.0.0.1:" + rtspPort() + "/fixture/source"),
                        () -> {},
                        deadline());
                ledger.ready(id, executor.start(id, codecs, () -> {}, deadline()));
            }
            assertThat(ledger.usage(node.nodeId()).sources()).isEqualTo(1);
            assertThat(
                            sql.queryForObject(
                                    "SELECT COUNT(*) FROM preview_operation WHERE state='SUCCEEDED'",
                                    Integer.class))
                    .isEqualTo(3);
            executor.close(viewers.getFirst(), deadline());
            ledger.closed(viewers.getFirst());
            executor.renew(viewers.getLast(), deadline());
            assertThat(ledger.usage(node.nodeId()).viewers()).isEqualTo(1);
        } finally {
            for (String id : viewers) {
                executor.close(id, deadline());
                ledger.closed(id);
            }
        }
        assertThat(ledger.usage(node.nodeId())).isEqualTo(PreviewBudget.Usage.empty());
    }

    private static PreviewDeadline deadline() {
        return PreviewDeadline.after(Duration.ofSeconds(10));
    }

    private static int rtspPort() {
        return Integer.parseInt(System.getenv("SF_PREVIEW_DIRECT_ZLM_RTSP_PORT"));
    }

    private static ZlmDirectConnection connection() {
        int apiPort = Integer.parseInt(System.getenv("SF_PREVIEW_DIRECT_ZLM_API_PORT"));
        Path secret = Path.of(System.getenv("SF_PREVIEW_DIRECT_ZLM_SECRET_FILE"));
        return new ZlmDirectConnection(
                "zlm-1234567890abcdef",
                "isolated",
                URI.create("http://127.0.0.1:" + apiPort),
                secret,
                "127.0.0.1");
    }

    private static void awaitH264(
            ZlmDirectGateway gateway,
            ZlmDirectConnection connection,
            ZlmDirectGateway.Stream stream)
            throws InterruptedException {
        for (int attempt = 0; attempt < 20; attempt++) {
            var stats =
                    gateway.stats(connection, stream, PreviewDeadline.after(Duration.ofSeconds(3)));
            if ("READY".equals(stats.state()) && "H264".equals(stats.videoCodec())) return;
            Thread.sleep(200);
        }
        throw new AssertionError("Isolated ZLM did not expose a ready H264 track");
    }
}
