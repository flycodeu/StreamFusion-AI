package com.streamfusion.platform.camera;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import com.streamfusion.platform.camera.access.model.CameraScanRequest;
import com.streamfusion.platform.camera.access.service.CameraNetworkScan;
import com.streamfusion.platform.camera.config.CameraProperties;
import com.streamfusion.platform.camera.network.CameraNetworkPolicy;
import com.streamfusion.platform.camera.transport.http.CameraHttpTransport;
import java.net.ServerSocket;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

class CameraNetworkScanTest {
    @Test
    void boundsLiteralAddressesAndChecksEveryDestinationBeforeQueueing() {
        var properties = new CameraProperties();
        var policy = new CameraProperties.NetworkPolicy();
        policy.setCidrs(List.of("10.0.0.0/16"));
        properties.setNetworkPolicies(Map.of("test", policy));
        var scan =
                new CameraNetworkScan(
                        new CameraNetworkPolicy(properties), mock(CameraHttpTransport.class));
        var fullSubnet = scan.prepare(input("10.0.1.0/24", null, null, List.of(80, 443))).hosts();
        assertThat(fullSubnet).hasSize(256).startsWith("10.0.1.0").endsWith("10.0.1.255");
        assertThat(scan.prepare(input(null, "10.0.1.0", "10.0.1.255", List.of(80))).hosts())
                .isEqualTo(fullSubnet);
        assertThat(scan.prepare(input(null, "10.0.1.1", "10.0.1.3", List.of(80))).hosts())
                .containsExactly("10.0.1.1", "10.0.1.2", "10.0.1.3");
        for (var value :
                List.of(
                        input("10.0.0.0/23", null, null, List.of(80)),
                        input(null, "10.0.1.0", "10.0.2.0", List.of(80)),
                        input("127.0.0.1/32", null, null, List.of(80)),
                        input(null, "10.0.255.250", "10.1.0.1", List.of(80)),
                        input(null, "10.0.1.2", "10.0.1.1", List.of(80)),
                        input(null, "camera.example", "camera.example", List.of(80)),
                        input("10.0.1.1/32", null, null, List.of(80, 80)),
                        input("10.0.1.1/32", null, null, List.of(80, 81, 82, 83, 84))))
            assertThatThrownBy(() -> scan.prepare(value)).isInstanceOf(RuntimeException.class);
    }

    @Test
    void reportsAllAddressesInAnApprovedSlash24() {
        var properties = new CameraProperties();
        var policy = new CameraProperties.NetworkPolicy();
        policy.setCidrs(List.of("192.0.2.0/24"));
        properties.setNetworkPolicies(Map.of("test", policy));
        var transport = mock(CameraHttpTransport.class);
        when(transport.tcpOpen(eq("192.0.2.255"), eq(80), eq("test"), any(), anyLong()))
                .thenReturn(true);
        var scan = new CameraNetworkScan(new CameraNetworkPolicy(properties), transport);
        var plan = scan.prepare(input("192.0.2.0/24", null, null, List.of(80)));
        var result = scan.execute(plan, () -> {});
        assertThat(result.complete()).isTrue();
        assertThat(result.scannedTargets()).isEqualTo(256);
        assertThat(result.totalTargets()).isEqualTo(256);
        assertThat(result.hosts())
                .extracting(CameraNetworkScan.Host::host)
                .containsExactly("192.0.2.255");
    }

    @Test
    void selectsOneConfiguredNetworkForTheWholeRangeAndHonorsExplicitBindings() {
        var properties = new CameraProperties();
        var site = new CameraProperties.NetworkPolicy();
        site.setCidrs(List.of("10.4.0.0/16"));
        var cameras = new CameraProperties.NetworkPolicy();
        cameras.setCidrs(List.of("10.4.1.0/24"));
        cameras.setHosts(List.of("camera.example.org"));
        properties.setNetworkPolicies(Map.of("site", site, "cameras", cameras));
        var rules = new CameraNetworkPolicy(properties);
        var scan = new CameraNetworkScan(rules, mock(CameraHttpTransport.class));
        assertThat(rules.resolvePolicy(null, List.of("10.4.1.10"))).isEqualTo("cameras");
        assertThat(rules.resolvePolicy(null, List.of("CAMERA.EXAMPLE.ORG"))).isEqualTo("cameras");
        assertThat(
                        scan.prepare(
                                        new CameraScanRequest(
                                                "test",
                                                null,
                                                null,
                                                "10.4.1.255",
                                                "10.4.2.1",
                                                List.of(80)))
                                .networkPolicyKey())
                .isEqualTo("site");
        assertThatThrownBy(() -> rules.resolvePolicy("cameras", List.of("10.4.2.1")))
                .isInstanceOf(RuntimeException.class);
        assertThatThrownBy(() -> rules.resolvePolicy(null, List.of("unlisted.example.org")))
                .isInstanceOf(RuntimeException.class);
        properties.setNetworkPolicies(Map.of("other", cameras, "cameras", cameras));
        assertThatThrownBy(() -> rules.resolvePolicy(null, List.of("10.4.1.10")))
                .isInstanceOfSatisfying(
                        com.streamfusion.platform.common.exception.BusinessException.class,
                        ex ->
                                assertThat(ex.diagnosticReason())
                                        .isEqualTo("CAMERA_NETWORK_AMBIGUOUS"));
        properties.setNetworkPolicies(Map.of("cameras", cameras));
        assertThatThrownBy(
                        () ->
                                scan.prepare(
                                        new CameraScanRequest(
                                                "test",
                                                null,
                                                null,
                                                "10.4.1.255",
                                                "10.4.2.1",
                                                List.of(80))))
                .isInstanceOfSatisfying(
                        com.streamfusion.platform.common.exception.BusinessException.class,
                        ex ->
                                assertThat(ex.diagnosticReason())
                                        .isEqualTo("CAMERA_NETWORK_UNMATCHED"));
    }

    @Test
    void scanConnectsWithoutProtocolBytesAndStopsOnRevokedActor() throws Exception {
        var rules = mock(CameraNetworkPolicy.class);
        when(rules.host(anyString(), anyString())).thenAnswer(i -> i.getArgument(0));
        var transport = new CameraHttpTransport(rules);
        try (var server = new ServerSocket(0, 1, java.net.InetAddress.getByName("127.0.0.1"))) {
            var scan = new CameraNetworkScan(rules, transport);
            var plan =
                    new CameraNetworkScan.Plan(
                            "fixture", List.of("127.0.0.1"), List.of(server.getLocalPort()));
            var checks = new AtomicInteger();
            var result = scan.execute(plan, checks::incrementAndGet);
            assertThat(result.complete()).isTrue();
            assertThat(result.scannedTargets()).isOne();
            assertThat(result.hosts().getFirst().identityConfidence()).isEqualTo("PORT_OPEN_ONLY");
            try (var accepted = server.accept()) {
                assertThat(accepted.getInputStream().read()).isEqualTo(-1);
            }
            assertThat(checks.get()).isGreaterThanOrEqualTo(3);
            assertThatThrownBy(
                            () ->
                                    scan.execute(
                                            plan,
                                            () -> {
                                                throw new IllegalStateException("revoked");
                                            }))
                    .hasMessage("revoked");
        } finally {
            transport.close();
        }
    }

    private CameraScanRequest input(String cidr, String start, String end, List<Integer> ports) {
        return new CameraScanRequest("test", "test", cidr, start, end, ports);
    }
}
