package com.streamfusion.platform.media.preview.node;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

import com.streamfusion.platform.media.preview.PreviewDeadline;
import com.streamfusion.platform.media.preview.PreviewFailure;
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
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.transaction.support.TransactionSynchronizationManager;

class ZlmDirectExecutorTest {
    @TempDir Path directory;
    private static final String VIEWER = "12345678-1234-1234-1234-123456789abc";
    private static final String NODE = "zlm-1234567890abcdef";

    @Test
    void expiredUnknownOpenBecomesClosedOnlyAfterExactCleanup() throws Exception {
        var fixture = fixture(System.currentTimeMillis() - 1);
        fixture.executor.close(VIEWER, PreviewDeadline.after(Duration.ofSeconds(3)));
        assertThat(
                        fixture.sql.queryForObject(
                                "SELECT state FROM preview_operation WHERE viewer_id=?",
                                String.class,
                                VIEWER))
                .isEqualTo("CLOSED");
        verify(fixture.gateway, times(2)).close(any(), any(), any());
    }

    @Test
    void uncertainOpenRetainsOwnershipDuringLateCreateFence() throws Exception {
        var fixture = fixture(System.currentTimeMillis() + 30000);
        assertThatThrownBy(
                        () ->
                                fixture.executor.close(
                                        VIEWER, PreviewDeadline.after(Duration.ofSeconds(3))))
                .isInstanceOf(PreviewFailure.class)
                .hasMessageContaining("CLEANUP_PENDING");
        assertThat(
                        fixture.sql.queryForObject(
                                "SELECT state FROM preview_operation WHERE viewer_id=?",
                                String.class,
                                VIEWER))
                .isEqualTo("PENDING");
    }

    @Test
    void concurrentViewersCloseTheirOutputsAndExactlyOneClosesTheSharedSource() throws Exception {
        var fixture = fixture(System.currentTimeMillis() - 1);
        String second = UUID.randomUUID().toString();
        fixture.reserve(second);
        try (var workers = Executors.newFixedThreadPool(2)) {
            var firstClose = workers.submit(() -> fixture.executor.close(VIEWER, deadline()));
            var secondClose = workers.submit(() -> fixture.executor.close(second, deadline()));
            firstClose.get(8, TimeUnit.SECONDS);
            secondClose.get(8, TimeUnit.SECONDS);
        }
        // Both media closes finish before either caller can finalize its reservation.
        verify(fixture.gateway, times(3)).close(any(), any(), any());
        assertThat(fixture.ledger.usage(NODE).viewers()).isEqualTo(1);
        fixture.ledger.closed(VIEWER);
        fixture.ledger.closed(second);
        assertThat(fixture.ledger.usage(NODE)).isEqualTo(PreviewBudget.Usage.empty());
    }

    @Test
    void pendingSourceOpenSurvivesReleaseOfItsOriginalViewerUntilLastViewerRetries()
            throws Exception {
        var fixture = fixture(System.currentTimeMillis() + 60_000);
        String second = UUID.randomUUID().toString();
        fixture.reserve(second);
        fixture.executor.close(VIEWER, deadline());
        fixture.ledger.closed(VIEWER);
        assertThat(fixture.ledger.hasUnresolvedOperations(NODE)).isTrue();
        assertThatThrownBy(() -> fixture.executor.close(second, deadline()))
                .isInstanceOf(PreviewFailure.class)
                .hasMessageContaining("CLEANUP_PENDING");
        assertThat(fixture.ledger.usage(NODE).viewers()).isEqualTo(1);
        fixture.sql.update("UPDATE preview_operation SET deadline_at=0 WHERE viewer_id=?", VIEWER);
        fixture.executor.close(second, deadline());
        fixture.ledger.closed(second);
        assertThat(fixture.ledger.hasUnresolvedOperations(NODE)).isFalse();
        assertThat(fixture.ledger.usage(NODE)).isEqualTo(PreviewBudget.Usage.empty());
    }

    private static PreviewDeadline deadline() {
        return PreviewDeadline.after(Duration.ofSeconds(3));
    }

    private Fixture fixture(long notBefore) throws Exception {
        var data = PreviewTestDatabase.create();
        var sql = new JdbcTemplate(data);
        var repository = new PreviewNodeRepository(sql);
        var ledger =
                new PreviewReservationLedger(
                        sql, repository, new DataSourceTransactionManager(data));
        var gateway = mock(ZlmDirectGateway.class);
        var connection =
                new ZlmDirectConnection(
                        NODE,
                        URI.create("http://127.0.0.1:8080"),
                        directory.resolve("secret"),
                        "127.0.0.1");
        var budget = PreviewBudget.defaults(64, 0);
        repository.registerZlm(connection, budget, 100, "cfg");
        repository.policy(NODE, "REMOTE", 100, budget, 0);
        var executor = new ZlmDirectExecutor(repository, gateway, ledger);
        var fixture = new Fixture(sql, ledger, repository.node(NODE), gateway, executor);
        fixture.reserve(VIEWER);
        doAnswer(
                        call -> {
                            assertThat(
                                            TransactionSynchronizationManager
                                                    .isActualTransactionActive())
                                    .isFalse();
                            assertThat(ledger.hasUnresolvedOperations(NODE)).isTrue();
                            throw new PreviewFailure("ZLM_UNAVAILABLE");
                        })
                .when(gateway)
                .open(any(), any(), any(), any());
        assertThatThrownBy(
                        () ->
                                executor.attachSource(
                                        VIEWER,
                                        new SourceKey(7L, "conn"),
                                        () -> URI.create("rtsp://127.0.0.1/source"),
                                        () -> {},
                                        deadline()))
                .isInstanceOf(PreviewFailure.class)
                .hasMessageContaining("ZLM_UNAVAILABLE");
        sql.update(
                "UPDATE preview_operation SET deadline_at=? WHERE viewer_id=?", notBefore, VIEWER);
        return fixture;
    }

    private record Fixture(
            JdbcTemplate sql,
            PreviewReservationLedger ledger,
            PreviewNodeRepository.Node node,
            ZlmDirectGateway gateway,
            ZlmDirectExecutor executor) {
        void reserve(String viewer) {
            ledger.reserve(viewer, new SourceKey(7L, "conn"), List.of("H264"), node, "boot");
        }
    }
}
