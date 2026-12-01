package com.streamfusion.platform.camera.status.plan;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;

import com.fasterxml.jackson.databind.JsonNode;
import com.streamfusion.platform.camera.device.mapper.CameraChannelMapper;
import com.streamfusion.platform.camera.device.mapper.CameraProfileMapper;
import com.streamfusion.platform.camera.driver.spi.CameraAccessCatalog;
import com.streamfusion.platform.camera.group.CameraGroupService;
import com.streamfusion.platform.camera.locator.CameraLocatorService;
import com.streamfusion.platform.camera.protocol.CameraStreamProtocol;
import com.streamfusion.platform.camera.scope.CameraAccessService;
import com.streamfusion.platform.camera.source.CameraCryptoService;
import com.streamfusion.platform.camera.status.CameraStatusLayer;
import com.streamfusion.platform.camera.status.CameraStatusProperties;
import com.streamfusion.platform.camera.status.execution.CameraStatusCheckMapper;
import com.streamfusion.platform.camera.status.execution.CameraStatusExecutionGuard;
import com.streamfusion.platform.camera.status.execution.CameraStatusFactWriter;
import com.streamfusion.platform.camera.status.execution.CameraStatusService;
import com.streamfusion.platform.camera.status.execution.CameraStatusSnapshotMapper;
import com.streamfusion.platform.camera.status.execution.CameraStatusWorker;
import com.streamfusion.platform.camera.status.probe.CameraMediaEvidence;
import com.streamfusion.platform.camera.status.probe.CameraPlatformProbe;
import com.streamfusion.platform.camera.status.probe.CameraProbeResult;
import com.streamfusion.platform.camera.status.probe.CameraRtspTargetService;
import com.streamfusion.platform.camera.status.probe.RtspDescribeProbe;
import com.streamfusion.platform.support.CameraTestSupport;
import com.streamfusion.platform.system.access.service.AccessService;
import com.streamfusion.platform.system.access.service.AccessWriteLock;
import com.streamfusion.platform.system.auth.service.CurrentUserService;
import com.streamfusion.platform.system.user.service.UserService;
import java.net.URI;
import java.time.*;
import java.util.*;
import java.util.concurrent.CompletableFuture;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ApplicationContext;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/** Real HTTP/SQL/auth with a controlled worker; not real camera or thousand-stream acceptance. */
class CameraStatusPlanIntegrationTest extends CameraTestSupport {
    @Autowired ApplicationContext context;
    @MockitoBean CameraStatusWorker worker;
    @MockitoBean com.streamfusion.platform.camera.driver.hikplatform.HikPlatformApi platformApi;
    final Map<Long, CameraStatusWorker.Request> submitted = new HashMap<>();
    final Map<Long, CompletableFuture<CameraProbeResult>> futures = new HashMap<>();
    MutableClock clock;
    CameraStatusService background;
    CameraStatusPlanService scheduler;

    @BeforeEach
    void prepare() {
        submitted.clear();
        futures.clear();
        clock = new MutableClock();
        background =
                new CameraStatusService(
                        bean(CameraStatusCheckMapper.class),
                        new CameraStatusFactWriter(
                                bean(CameraStatusSnapshotMapper.class),
                                bean(CameraRtspTargetService.class),
                                clock),
                        bean(CameraChannelMapper.class),
                        bean(CameraProfileMapper.class),
                        bean(CameraAccessService.class),
                        bean(CameraCryptoService.class),
                        bean(CameraRtspTargetService.class),
                        worker,
                        bean(CameraStatusProperties.class),
                        new CameraStatusExecutionGuard(
                                bean(CameraAccessService.class),
                                bean(CameraCryptoService.class),
                                bean(CameraRtspTargetService.class),
                                bean(CurrentUserService.class),
                                bean(UserService.class),
                                bean(AccessService.class),
                                mock(ObjectProvider.class),
                                bean(CameraStatusPlanMapper.class),
                                clock),
                        bean(AccessWriteLock.class),
                        bean(PlatformTransactionManager.class),
                        clock,
                        bean(CameraStatusPlanMapper.class),
                        bean(com.streamfusion.platform.monitor.diagnostics.DiagnosticLog.class));
        scheduler =
                new CameraStatusPlanService(
                        bean(CameraStatusPlanMapper.class),
                        bean(CameraStatusPlanTargetMapper.class),
                        bean(CameraChannelMapper.class),
                        bean(CameraProfileMapper.class),
                        bean(CameraAccessService.class),
                        bean(AccessWriteLock.class),
                        bean(CameraCryptoService.class),
                        bean(CameraRtspTargetService.class),
                        background,
                        bean(CameraStatusProperties.class),
                        bean(PlatformTransactionManager.class),
                        clock,
                        bean(com.streamfusion.platform.audit.service.AuditService.class),
                        bean(CameraGroupService.class),
                        bean(CameraStatusPlanTargetsService.class));
        when(worker.trySubmit(any())).thenAnswer(call -> recordSubmission(call.getArgument(0)));
        when(worker.trySubmitBatch(anyList()))
                .thenAnswer(
                        call -> {
                            List<CameraStatusWorker.Request> requests = call.getArgument(0);
                            return requests.stream().map(this::recordSubmission).toList();
                        });
    }

    private CameraStatusWorker.Submission recordSubmission(CameraStatusWorker.Request request) {
        submitted.put(request.checkId(), request);
        var future = new CompletableFuture<CameraProbeResult>();
        futures.put(request.checkId(), future);
        return new CameraStatusWorker.Submission(true, null, future);
    }

    @AfterEach
    void release() {
        new ArrayList<>(futures.values())
                .forEach(
                        future ->
                                future.complete(
                                        new CameraProbeResult(
                                                CameraProbeResult.Outcome.NOT_EXECUTED,
                                                "WORKER_STOPPED",
                                                0,
                                                0,
                                                null)));
    }

    @Test
    void connectionThenVideoIsDurableBoundedAndNeverReplayed() throws Exception {
        var auth = admin();
        var camera = enabled(auth);
        var body =
                new HashMap<>(
                        input(List.of(deviceOfChannel(camera.path("cameraId").asText())), 60, 24));
        body.put("checkVideo", true);
        var plan = write(post("/camera-status/plans"), auth, body, 201);
        assertThat(plan.path("checkVideo").asBoolean()).isTrue();
        assertThat(write(post("/camera-status/plans"), auth, body, 201).path("planId"))
                .isEqualTo(plan.path("planId"));
        clock.value = Instant.parse(plan.path("startAt").asText());
        scheduler.tick();
        var control = submitted.values().iterator().next();
        assertThat(control.layer()).isEqualTo(CameraStatusLayer.CONTROL);
        scheduler.tick();
        assertThat(submitted).hasSize(1);
        completeConnection(control, CameraProbeResult.Outcome.ACCESSIBLE);
        // Startup recovery must not erase the completed connection hand-off.
        background.recoverInterruptedOnStartup();
        scheduler.tick();
        var media =
                submitted.values().stream()
                        .filter(r -> r.layer() == CameraStatusLayer.MEDIA)
                        .findFirst()
                        .orElseThrow();
        assertThat(submitted).hasSize(2);
        scheduler.tick();
        assertThat(submitted).hasSize(2);
        media.beforeProbe().run();
        var started = clock.instant();
        clock.value = started.plusSeconds(5);
        futures.get(media.checkId())
                .complete(
                        new CameraProbeResult(
                                CameraProbeResult.Outcome.ACCESSIBLE,
                                "MEDIA_RECEIVING",
                                0,
                                5000,
                                new CameraMediaEvidence(
                                        started, clock.instant(), 10, 100, 3, 2500)));
        scheduler.tick();
        assertThat(submitted).hasSize(2);
        assertThat(
                        bean(CameraStatusSnapshotMapper.class)
                                .get(media.streamProfileId(), "MEDIA")
                                .getValue())
                .isEqualTo("ACCESSIBLE");
        assertThat(
                        bean(CameraStatusPlanMapper.class)
                                .mediaTargetsPerMinute(
                                        LocalDateTime.ofInstant(
                                                clock.instant(), ZoneId.of("Asia/Shanghai"))))
                .isCloseTo(1.0 / 60, within(0.0001));
        assertThat(
                        bean(CameraStatusPlanMapper.class)
                                .requestsPerMinute(
                                        LocalDateTime.ofInstant(
                                                clock.instant(), ZoneId.of("Asia/Shanghai")),
                                        List.of("HIK_PLATFORM"),
                                        CameraStreamProtocol.streamKinds(),
                                        100))
                .isCloseTo(2.0 / 60, within(0.0001));
    }

    @Test
    void mediaOnlyTargetsRequireOptInAndUseOneRequestAndOneMediaSlot() throws Exception {
        var auth = admin();
        seedRtmpTarget();
        write(post("/camera-status/plans"), auth, input(List.of("7101"), 60, 24), 409);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM camera_status_plan", Integer.class))
                .isZero();

        var body = new HashMap<>(input(List.of("7101"), 60, 24));
        body.put("checkVideo", true);
        var plan = write(post("/camera-status/plans"), auth, body, 201);
        var planMapper = bean(CameraStatusPlanMapper.class);
        var now = LocalDateTime.ofInstant(clock.instant(), ZoneId.of("Asia/Shanghai"));
        assertThat(planMapper.mediaTargetsPerMinute(now)).isCloseTo(1.0 / 60, within(0.0001));
        assertThat(
                        planMapper.requestsPerMinute(
                                now, List.of(), CameraStreamProtocol.streamKinds(), 100))
                .isCloseTo(1.0 / 60, within(0.0001));
        clock.value = Instant.parse(plan.path("startAt").asText());
        scheduler.tick();
        assertThat(submitted).hasSize(1);
        assertThat(submitted.values().iterator().next().layer()).isEqualTo(CameraStatusLayer.MEDIA);
        scheduler.tick();
        assertThat(submitted).hasSize(1);

        var mediaBody = new HashMap<>(input(List.of("7101"), 60, 24));
        mediaBody.put("layer", "MEDIA");
        write(post("/camera-status/plans"), auth, mediaBody, 201);
        assertThat(planMapper.mediaTargetsPerMinute(now)).isCloseTo(2.0 / 60, within(0.0001));
    }

    @Test
    void existingPureControlStreamPlanCannotDispatchOrResumeWithoutVideoOptIn() throws Exception {
        var auth = admin();
        seedRtmpTarget();
        var body = new HashMap<>(input(List.of("7101"), 60, 24));
        body.put("checkVideo", true);
        var plan = write(post("/camera-status/plans"), auth, body, 201);
        long planId = plan.path("planId").asLong();
        jdbc.update(
                "UPDATE camera_status_plan SET state='STOPPED',check_video=0,media_target_count=0 WHERE id=?",
                planId);
        write(
                post("/camera-status/plans/" + planId + "/resume"),
                auth,
                Map.of("version", plan.path("version").asText()),
                409);
        jdbc.update("UPDATE camera_status_plan SET state='ACTIVE' WHERE id=?", planId);
        clock.value = Instant.parse(plan.path("startAt").asText());
        scheduler.tick();
        assertThat(submitted).isEmpty();
        assertThat(
                        jdbc.queryForObject(
                                "SELECT reason_code FROM camera_status_plan_target WHERE plan_id=?",
                                String.class,
                                planId))
                .isEqualTo("STATUS_LAYER_NOT_APPLICABLE");
        assertThat(
                        jdbc.queryForObject(
                                "SELECT blocked FROM camera_status_plan_target WHERE plan_id=?",
                                Boolean.class,
                                planId))
                .isTrue();
    }

    private void seedRtmpTarget() {
        jdbc.update(
                "INSERT INTO camera_source (id,name,connection_category,adapter_type,network_policy_key,rtsp_port,created_at,updated_at) VALUES(7100,'RTMP demo','STREAM','RTMP','test',1935,CURRENT_TIMESTAMP,CURRENT_TIMESTAMP)");
        jdbc.update(
                "INSERT INTO camera_source_endpoint (id,source_id,purpose,scheme,host,port,auth_mode,created_at,updated_at) VALUES(7100,7100,'STREAM','rtmp','10.0.1.5',1935,'NONE',CURRENT_TIMESTAMP,CURRENT_TIMESTAMP)");
        jdbc.update("INSERT INTO camera_device (id,lifecycle) VALUES(7101,'ENABLED')");
        jdbc.update(
                "INSERT INTO camera_channel (id,source_id,device_id,name,lifecycle,mapping_origin) VALUES(7101,7100,7101,'RTMP demo','ENABLED','ADAPTER')");
        jdbc.update(
                "INSERT INTO camera_channel_source (source_id,external_channel_key,channel_id) VALUES(7100,'rtmp-demo',7101)");
        jdbc.update(
                "INSERT INTO camera_stream_profile (id,source_id,channel_id,external_profile_key,label,usage_hint,enabled) VALUES(7102,7100,7101,'main','Main','MAIN',1)");
        new TransactionTemplate(bean(PlatformTransactionManager.class))
                .executeWithoutResult(
                        transaction ->
                                bean(CameraLocatorService.class)
                                        .createImported(
                                                7100,
                                                7102,
                                                "rtmp-demo",
                                                "main",
                                                new CameraAccessCatalog.Locator(
                                                        "RTMP",
                                                        URI.create("rtmp://10.0.1.5/live/demo"),
                                                        null,
                                                        null),
                                                554));
    }

    @Test
    void failedConnectionSkipsVideoAndNextHourStartsWithConnectionAgain() throws Exception {
        var auth = admin();
        var camera = enabled(auth);
        var body =
                new HashMap<>(
                        input(List.of(deviceOfChannel(camera.path("cameraId").asText())), 60, 24));
        body.put("checkVideo", true);
        var plan = write(post("/camera-status/plans"), auth, body, 201);
        clock.value = Instant.parse(plan.path("startAt").asText());
        scheduler.tick();
        var control = submitted.values().iterator().next();
        completeConnection(control, CameraProbeResult.Outcome.FAILED);
        scheduler.tick();
        assertThat(submitted).hasSize(1);
        clock.value = clock.value.plusSeconds(3600);
        scheduler.tick();
        assertThat(submitted).hasSize(2);
        assertThat(submitted.values()).allMatch(r -> r.layer() == CameraStatusLayer.CONTROL);
        assertThat(bean(CameraStatusSnapshotMapper.class).get(control.streamProfileId(), "MEDIA"))
                .isNull();
    }

    @Test
    void stoppedAndResumedPlanCannotUseAnOldConnectionToStartVideo() throws Exception {
        var auth = admin();
        var camera = enabled(auth);
        var body =
                new HashMap<>(
                        input(List.of(deviceOfChannel(camera.path("cameraId").asText())), 60, 24));
        body.put("checkVideo", true);
        var plan = write(post("/camera-status/plans"), auth, body, 201);
        clock.value = Instant.parse(plan.path("startAt").asText());
        scheduler.tick();
        completeConnection(
                submitted.values().iterator().next(), CameraProbeResult.Outcome.ACCESSIBLE);
        write(
                post("/camera-status/plans/" + plan.path("planId").asText() + "/stop"),
                auth,
                Map.of("version", "0"),
                200);
        scheduler.tick();
        assertThat(submitted).hasSize(1);
        write(
                post("/camera-status/plans/" + plan.path("planId").asText() + "/resume"),
                auth,
                Map.of("version", "1"),
                200);
        scheduler.tick();
        assertThat(submitted).hasSize(1);
        clock.value = clock.value.plusSeconds(1);
        scheduler.tick();
        assertThat(submitted).hasSize(2);
        assertThat(submitted.values()).allMatch(r -> r.layer() == CameraStatusLayer.CONTROL);
    }

    @Test
    void changedConfigurationBetweenStagesBlocksVideo() throws Exception {
        var auth = admin();
        var camera = enabled(auth);
        var body =
                new HashMap<>(
                        input(List.of(deviceOfChannel(camera.path("cameraId").asText())), 60, 24));
        body.put("checkVideo", true);
        var plan = write(post("/camera-status/plans"), auth, body, 201);
        clock.value = Instant.parse(plan.path("startAt").asText());
        scheduler.tick();
        completeConnection(
                submitted.values().iterator().next(), CameraProbeResult.Outcome.ACCESSIBLE);
        jdbc.update(
                "UPDATE camera_source_endpoint SET port=8554 WHERE source_id=? AND purpose='RTSP'",
                camera.path("sourceId").asLong());
        scheduler.tick();
        assertThat(submitted).hasSize(1);
        assertThat(
                        bean(CameraStatusPlanTargetMapper.class)
                                .forPlan(plan.path("planId").asLong())
                                .getFirst()
                                .getBlocked())
                .isTrue();
    }

    @Test
    void oldSuccessfulConnectionCannotStartVideoAfterTheNextSlot() throws Exception {
        var auth = admin();
        var camera = enabled(auth);
        var body =
                new HashMap<>(
                        input(List.of(deviceOfChannel(camera.path("cameraId").asText())), 60, 24));
        body.put("checkVideo", true);
        var plan = write(post("/camera-status/plans"), auth, body, 201);
        clock.value = Instant.parse(plan.path("startAt").asText());
        scheduler.tick();
        completeConnection(
                submitted.values().iterator().next(), CameraProbeResult.Outcome.ACCESSIBLE);
        clock.value = clock.value.plusSeconds(3600);
        scheduler.tick();
        assertThat(submitted).hasSize(2);
        assertThat(submitted.values()).allMatch(r -> r.layer() == CameraStatusLayer.CONTROL);
    }

    @Test
    void platformOnlineIsNeverUsedAsVideoEvidence() throws Exception {
        var auth = admin();
        long group = enabled(auth).path("groupId").asLong();
        platformFixture(auth, group, 1, 10000);
        var body = new HashMap<>(input(List.of("10000"), 60, 24));
        body.put("checkVideo", true);
        var plan = write(post("/camera-status/plans"), auth, body, 201);
        clock.value = Instant.parse(plan.path("startAt").asText());
        scheduler.tick();
        var online = submitted.values().iterator().next();
        assertThat(online.layer()).isEqualTo(CameraStatusLayer.UPSTREAM);
        online.beforeProbe().run();
        futures.get(online.checkId())
                .complete(
                        new CameraProbeResult(
                                CameraProbeResult.Outcome.ACCESSIBLE,
                                "PLATFORM_ONLINE",
                                0,
                                5,
                                null));
        scheduler.tick();
        assertThat(submitted).hasSize(1);
        assertThat(
                        bean(CameraStatusPlanMapper.class)
                                .mediaTargetsPerMinute(
                                        LocalDateTime.ofInstant(
                                                clock.instant(), ZoneId.of("Asia/Shanghai"))))
                .isZero();
        assertThat(bean(CameraStatusSnapshotMapper.class).get(online.streamProfileId(), "MEDIA"))
                .isNull();
    }

    @Test
    void combinedPlansCannotBypassTheMediaSamplingBudget() throws Exception {
        var auth = admin();
        var first = enabled(auth);
        var keys = new ArrayList<String>();
        keys.add(deviceOfChannel(first.path("cameraId").asText()));
        for (int i = 1; i < 15; i++) {
            var camera = camera(auth, first.path("sourceId").asText(), "视频预算" + i);
            setChannelPlacement(
                    camera.path("cameraId").asLong(), first.path("groupId").asLong(), "ENABLED");
            keys.add(deviceOfChannel(camera.path("cameraId").asText()));
        }
        var body = new HashMap<>(input(keys, 5, 24));
        body.put("checkVideo", true);
        write(post("/camera-status/plans"), auth, body, 429);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM camera_status_plan", Integer.class))
                .isZero();
    }

    @Test
    void videoOptionReservesMediaCapacityAndRejectsIncompatibleParallelism() throws Exception {
        var auth = admin();
        var camera = enabled(auth);
        var body =
                new HashMap<>(
                        input(List.of(deviceOfChannel(camera.path("cameraId").asText())), 5, 24));
        body.put("checkVideo", true);
        body.put("dispatchMode", "PARALLEL");
        body.put("parallelism", 2);
        write(post("/camera-status/plans"), auth, body, 400);
        body.put("parallelism", 1);
        bean(CameraStatusProperties.class).setStartIntervalMs(60_000);
        try {
            // Each combined target costs two requests, not one.
            for (int i = 0; i < 2; i++) {
                body.put("clientRequestId", requestId());
                write(post("/camera-status/plans"), auth, body, 201);
            }
            body.put("clientRequestId", requestId());
            write(post("/camera-status/plans"), auth, body, 429);
        } finally {
            bean(CameraStatusProperties.class).setStartIntervalMs(250);
        }
    }

    private void completeConnection(
            CameraStatusWorker.Request request, CameraProbeResult.Outcome outcome) {
        request.beforeProbe().run();
        futures.get(request.checkId())
                .complete(
                        new CameraProbeResult(
                                outcome,
                                outcome == CameraProbeResult.Outcome.ACCESSIBLE
                                        ? "RTSP_DESCRIBE_OK"
                                        : "RTSP_TIMEOUT",
                                0,
                                5,
                                null));
    }

    @Test
    void fixedRepresentativeSlotsAreIdempotentAndContinueWithoutLoginSession() throws Exception {
        var auth = admin();
        var first = enabled(auth);
        var second = camera(auth, first.path("sourceId").asText(), "第二通道");
        setChannelPlacement(
                second.path("cameraId").asLong(), first.path("groupId").asLong(), "ENABLED");
        var body =
                input(
                        List.of(
                                deviceOfChannel(first.path("cameraId").asText()),
                                deviceOfChannel(second.path("cameraId").asText())),
                        60,
                        24);
        var plan = write(post("/camera-status/plans"), auth, body, 201);
        var replay = write(post("/camera-status/plans"), auth, body, 201);
        JsonNode stableReplay =
                ((com.fasterxml.jackson.databind.node.ObjectNode) replay).without("serverNow");
        JsonNode stablePlan =
                ((com.fasterxml.jackson.databind.node.ObjectNode) plan.deepCopy())
                        .without("serverNow");
        assertThat(stableReplay).isEqualTo(stablePlan);
        assertThat(
                        jdbc.queryForObject(
                                "SELECT COUNT(*) FROM sys_operation_log WHERE action='CAMERA_STATUS_PLAN_CREATE' AND target_id=?",
                                Integer.class,
                                plan.path("planId").asLong()))
                .isEqualTo(1);
        var changed = new HashMap<>(body);
        changed.put("intervalMinutes", 30);
        write(post("/camera-status/plans"), auth, changed, 409);
        assertThat(plan.path("targetCount").asInt()).isEqualTo(2);
        assertThat(read("/camera-status/plans", auth).get(0).path("nextAt").asText())
                .isEqualTo(plan.path("startAt").asText());
        var targets = bean(CameraStatusPlanTargetMapper.class).selectList(null);
        assertThat(targets).hasSize(2);
        assertThat(Duration.between(targets.get(0).getNextAt(), targets.get(1).getNextAt()).abs())
                .isEqualTo(Duration.ofMinutes(30));
        assertThat(read("/camera-devices/page", auth).toString()).contains("statusSummary");
        verifyNoInteractions(worker);
        auth.session().invalidate();
        clock.value = Instant.parse(plan.path("startAt").asText());
        scheduler.tick();
        scheduler.tick();
        assertThat(submitted).hasSize(1);
        var request = submitted.values().iterator().next();
        request.beforeProbe().run();
        futures.get(request.checkId())
                .complete(
                        new CameraProbeResult(
                                CameraProbeResult.Outcome.ACCESSIBLE,
                                "RTSP_DESCRIBE_OK",
                                200,
                                5,
                                null));
        assertThat(jdbc.queryForList("SELECT profile_id FROM camera_status_snapshot")).hasSize(1);
        assertThat(bean(CameraStatusCheckMapper.class).selectById(request.checkId()).getPlanId())
                .isEqualTo(plan.path("planId").asLong());
        var signedIn = login("CameraAdmin", "AdminPass1!");
        var summaries = read("/camera-devices/page", signedIn).path("items");
        for (var item : summaries) {
            assertThat(item.path("statusSummary").path("state").asText())
                    .isEqualTo(
                            item.path("deviceId")
                                            .asText()
                                            .equals(deviceOfChannel(requestCamera(request)))
                                    ? "ACCESSIBLE"
                                    : "NEVER");
        }
        for (var item : read("/camera-devices/page", signedIn).path("items")) {
            if (item.path("deviceId").asText().equals(deviceOfChannel(requestCamera(request))))
                assertThat(item.path("statusSummary").path("state").asText())
                        .isEqualTo("ACCESSIBLE");
        }
        jdbc.update(
                "UPDATE camera_channel SET default_preview_profile_id=(SELECT id FROM camera_stream_profile WHERE channel_id=? AND usage_hint='SUB') WHERE id=?",
                requestCamera(request),
                requestCamera(request));
        for (var item : read("/camera-devices/page", signedIn).path("items")) {
            assertThat(item.path("statusSummary").path("state").asText())
                    .isEqualTo(
                            item.path("deviceId")
                                            .asText()
                                            .equals(deviceOfChannel(requestCamera(request)))
                                    ? "ACCESSIBLE"
                                    : "NEVER");
        }
        assertThat(submitted).hasSize(1);
    }

    @Test
    void stopAndExpiryFenceLateResultsWithoutOfflineFacts() throws Exception {
        var auth = admin();
        var camera = enabled(auth);
        var plan = create(auth, camera, 60, 1);
        clock.value = Instant.parse(plan.path("startAt").asText());
        scheduler.tick();
        var request = submitted.values().iterator().next();
        request.beforeProbe().run();
        write(
                post("/camera-status/plans/" + plan.path("planId").asText() + "/stop"),
                auth,
                Map.of("version", "0"),
                200);
        futures.get(request.checkId())
                .complete(
                        new CameraProbeResult(
                                CameraProbeResult.Outcome.ACCESSIBLE,
                                "RTSP_DESCRIBE_OK",
                                200,
                                5,
                                null));
        assertThat(jdbc.queryForList("SELECT profile_id FROM camera_status_snapshot")).isEmpty();
        assertThat(
                        bean(CameraStatusCheckMapper.class)
                                .selectById(request.checkId())
                                .getExecutionState())
                .isEqualTo("SKIPPED");
        var another = create(auth, camera, 60, 1);
        assertThat(
                        jdbc.queryForObject(
                                "SELECT COUNT(*) FROM sys_operation_log WHERE action='CAMERA_STATUS_PLAN_STOP' AND target_id=?",
                                Integer.class,
                                plan.path("planId").asLong()))
                .isEqualTo(1);
        clock.value = Instant.parse(another.path("endAt").asText());
        scheduler.tick();
        assertThat(
                        bean(CameraStatusPlanMapper.class)
                                .selectById(another.path("planId").asLong())
                                .getState())
                .isEqualTo("EXPIRED");
        assertThat(submitted).hasSize(1);
    }

    @Test
    void stoppedRunningCheckCannotPublishAfterThePlanResumes() throws Exception {
        assertStoppedCheckCannotResume(true);
    }

    @Test
    void stoppedQueuedCheckCannotStartAfterThePlanResumes() throws Exception {
        assertStoppedCheckCannotResume(false);
    }

    private void assertStoppedCheckCannotResume(boolean running) throws Exception {
        var auth = admin();
        var camera = enabled(auth);
        var plan = create(auth, camera, 60, 24);
        clock.value = Instant.parse(plan.path("startAt").asText());
        scheduler.tick();
        var request = submitted.values().iterator().next();
        if (running) request.beforeProbe().run();
        var stopped =
                write(
                        post("/camera-status/plans/" + plan.path("planId").asText() + "/stop"),
                        auth,
                        Map.of("version", "0"),
                        200);
        write(
                post("/camera-status/plans/" + plan.path("planId").asText() + "/resume"),
                auth,
                Map.of("version", stopped.path("version").asText()),
                200);
        if (!running)
            assertThatThrownBy(() -> request.beforeProbe().run())
                    .hasMessage("CHECK_NO_LONGER_ACTIVE");
        futures.get(request.checkId())
                .complete(
                        new CameraProbeResult(
                                CameraProbeResult.Outcome.ACCESSIBLE,
                                "RTSP_DESCRIBE_OK",
                                200,
                                5,
                                null));
        assertThat(jdbc.queryForList("SELECT profile_id FROM camera_status_snapshot")).isEmpty();
        assertThat(
                        bean(CameraStatusCheckMapper.class)
                                .selectById(request.checkId())
                                .getResultValue())
                .isNull();
    }

    @Test
    void elapsedPlanFencesResultEvenBeforeExpiryMaintenance() throws Exception {
        var auth = admin();
        var camera = enabled(auth);
        var plan = create(auth, camera, 60, 1);
        clock.value = Instant.parse(plan.path("startAt").asText());
        scheduler.tick();
        var request = submitted.values().iterator().next();
        request.beforeProbe().run();
        // Move the plan deadline inside this running check's execution window.
        jdbc.update(
                "UPDATE camera_status_plan SET end_at=? WHERE id=?",
                LocalDateTime.ofInstant(clock.value.plusSeconds(1), ZoneId.of("Asia/Shanghai")),
                plan.path("planId").asLong());
        clock.value = clock.value.plusSeconds(2);
        futures.get(request.checkId())
                .complete(
                        new CameraProbeResult(
                                CameraProbeResult.Outcome.ACCESSIBLE,
                                "RTSP_DESCRIBE_OK",
                                200,
                                5,
                                null));
        assertThat(jdbc.queryForList("SELECT profile_id FROM camera_status_snapshot")).isEmpty();
        assertThat(
                        bean(CameraStatusCheckMapper.class)
                                .selectById(request.checkId())
                                .getReasonCode())
                .isEqualTo("PLAN_NO_LONGER_ACTIVE");
    }

    @Test
    void changedConnectionAndRevokedActorBlockTargetsBeforeNetworking() throws Exception {
        var auth = admin();
        var camera = enabled(auth);
        var plan = create(auth, camera, 60, 1);
        jdbc.update(
                "UPDATE camera_source_endpoint SET port=8554 WHERE source_id=?",
                camera.path("sourceId").asLong());
        clock.value = Instant.parse(plan.path("startAt").asText());
        scheduler.tick();
        assertThat(
                        bean(CameraStatusPlanTargetMapper.class)
                                .selectList(null)
                                .getFirst()
                                .getReasonCode())
                .isEqualTo("CONFIGURATION_CHANGED");
        var listed = read("/camera-status/plans", auth).get(0);
        assertThat(listed.path("blockedCount").asInt()).isEqualTo(1);
        assertThat(listed.path("nextAt").isNull()).isTrue();
        assertThat(listed.path("lastReasonCode").asText()).isEqualTo("CONFIGURATION_CHANGED");
        var another = create(auth, camera, 60, 1);
        jdbc.update("UPDATE sys_user SET status=2 WHERE username='CameraAdmin'");
        clock.value = Instant.parse(another.path("startAt").asText());
        scheduler.tick();
        assertThat(bean(CameraStatusPlanTargetMapper.class).selectList(null))
                .allMatch(target -> target.getBlocked());
        verifyNoInteractions(worker);
        assertThat(jdbc.queryForList("SELECT profile_id FROM camera_status_snapshot")).isEmpty();
    }

    @Test
    void missedSlotsAreNotReplayedAndBusyExecutionNeverProducesFailureFact() throws Exception {
        var auth = admin();
        var camera = enabled(auth);
        var plan = create(auth, camera, 60, 24);
        clock.value = Instant.parse(plan.path("startAt").asText()).plusSeconds(120);
        scheduler.tick();
        verifyNoInteractions(worker);
        assertThat(
                        bean(CameraStatusPlanTargetMapper.class)
                                .selectList(null)
                                .getFirst()
                                .getReasonCode())
                .isEqualTo("MISSED_SLOT");
        clock.value = Instant.parse(plan.path("startAt").asText()).plusSeconds(3600);
        scheduler.tick();
        var request = submitted.values().iterator().next();
        futures.get(request.checkId())
                .complete(
                        new CameraProbeResult(
                                CameraProbeResult.Outcome.NOT_EXECUTED, "WORKER_BUSY", 0, 0, null));
        assertThat(
                        bean(CameraStatusCheckMapper.class)
                                .selectById(request.checkId())
                                .getExecutionState())
                .isEqualTo("SKIPPED");
        assertThat(jdbc.queryForList("SELECT profile_id FROM camera_status_snapshot")).isEmpty();
        var listed = read("/camera-status/plans", auth).get(0);
        assertThat(listed.path("lastReasonCode").asText()).isEqualTo("WORKER_BUSY");
        assertThat(listed.path("progress").path("skipped").asInt()).isOne();
        assertThat(listed.path("progress").path("failed").asInt()).isZero();
        assertThat(listed.path("serverNow").asText()).isNotBlank();
    }

    @Test
    void thousandTargetsAreSpreadAndOneTickCannotSubmitThemAll() throws Exception {
        var auth = admin();
        var camera = enabled(auth);
        long source = camera.path("sourceId").asLong(), group = camera.path("groupId").asLong();
        var crypto = bean(CameraCryptoService.class);
        var keys = new ArrayList<String>();
        for (int index = 0; index < 1000; index++) {
            long device = 7000 + index, channel = 10000 + index, profile = 20000 + index;
            keys.add(Long.toString(device));
            jdbc.update("INSERT INTO camera_device(id,device_type) VALUES(?,'NVR')", device);
            jdbc.update(
                    "INSERT INTO camera_device_source(source_id,external_device_key,device_id) VALUES(?,?,?)",
                    source,
                    "recorder-" + index,
                    device);
            jdbc.update(
                    "INSERT INTO camera_channel(id,source_id,device_id,name,lifecycle,mapping_origin) VALUES(?,?,?,'批量通道','ENABLED','MANUAL')",
                    channel,
                    source,
                    device);
            addFixtureGroup(device, group);
            jdbc.update(
                    "INSERT INTO camera_channel_source(source_id,external_channel_key,channel_id) VALUES(?,?,?)",
                    source,
                    "bulk-" + index,
                    channel);
            jdbc.update(
                    "INSERT INTO camera_stream_profile(id,source_id,channel_id,external_profile_key,label,usage_hint) VALUES(?,?,?,'main','主流','MAIN')",
                    profile,
                    source,
                    channel);
            var secret =
                    crypto.encrypt(
                            "camera_profile_locator/" + source + "/" + profile + "/RTSP",
                            Map.of(
                                    "hostMode",
                                    "SOURCE",
                                    "transport",
                                    "TCP",
                                    "encodedPath",
                                    "/bulk/" + index,
                                    "rawQuery",
                                    ""),
                            16000);
            jdbc.update(
                    "INSERT INTO camera_profile_locator(profile_id,source_id,locator_kind,endpoint_purpose,config_ciphertext,config_nonce,config_tag,config_key_id,identity_digest,created_at,updated_at) VALUES(?,?,'RTSP','RTSP',?,?,?,?,?,CURRENT_TIMESTAMP,CURRENT_TIMESTAMP)",
                    profile,
                    source,
                    secret.ciphertext(),
                    secret.nonce(),
                    secret.tag(),
                    secret.keyId(),
                    crypto.digest("testkey", "fixture-identity", Long.toString(profile)));
        }
        var plan = write(post("/camera-status/plans"), auth, input(keys, 60, 24), 201);
        var targets =
                bean(CameraStatusPlanTargetMapper.class).selectList(null).stream()
                        .sorted(Comparator.comparing(CameraStatusPlanTargetEntity::getNextAt))
                        .toList();
        assertThat(targets).hasSize(1000);
        assertThat(targets.stream().map(CameraStatusPlanTargetEntity::getNextAt).distinct())
                .hasSize(1000);
        assertThat(Duration.between(targets.getFirst().getNextAt(), targets.getLast().getNextAt()))
                .isGreaterThan(Duration.ofMinutes(59));
        clock.value = Instant.parse(plan.path("startAt").asText());
        scheduler.tick();
        assertThat(submitted).hasSize(1);
        write(post("/camera-status/plans"), auth, input(keys, 15, 24), 429);
    }

    @Test
    void devicePlanChecksOnlyOneStableEnabledChannelIndependentOfPreviewDefault() throws Exception {
        var auth = admin();
        var first = enabled(auth);
        var second = camera(auth, first.path("sourceId").asText(), "另一路");
        jdbc.update("INSERT INTO camera_device(id,device_type) VALUES(7000,'NVR')");
        jdbc.update(
                "INSERT INTO camera_device_source(source_id,external_device_key,device_id) VALUES(?,'recorder',7000)",
                first.path("sourceId").asLong());
        jdbc.update(
                "UPDATE camera_channel SET device_id=7000,lifecycle='ENABLED' WHERE source_id=?",
                first.path("sourceId").asLong());
        addFixtureGroup(7000L, first.path("groupId").asLong());
        long sub =
                jdbc.queryForObject(
                        "SELECT id FROM camera_stream_profile WHERE channel_id=? AND usage_hint='SUB'",
                        Long.class,
                        first.path("cameraId").asLong());
        jdbc.update(
                "UPDATE camera_channel SET default_preview_profile_id=? WHERE id=?",
                sub,
                first.path("cameraId").asLong());
        var plan = write(post("/camera-status/plans"), auth, input(List.of("7000"), 60, 24), 201);
        assertThat(plan.path("targetCount").asInt()).isEqualTo(1);
        var target = bean(CameraStatusPlanTargetMapper.class).selectList(null).getFirst();
        assertThat(target.getChannelId()).isEqualTo(first.path("cameraId").asLong());
        assertThat(target.getProfileId()).isEqualTo(sub);
        assertThat(target.getChannelId()).isNotEqualTo(second.path("cameraId").asLong());
        jdbc.update(
                "UPDATE camera_channel SET default_preview_profile_id=NULL WHERE id=?",
                first.path("cameraId").asLong());
        var fallback =
                write(post("/camera-status/plans"), auth, input(List.of("7000"), 60, 24), 201);
        assertThat(
                        jdbc.queryForObject(
                                "SELECT profile_id FROM camera_status_plan_target WHERE plan_id=?",
                                Long.class,
                                fallback.path("planId").asLong()))
                .isEqualTo(sub);
        jdbc.update(
                "UPDATE camera_channel SET lifecycle='DISABLED' WHERE id=?",
                first.path("cameraId").asLong());
        var next = write(post("/camera-status/plans"), auth, input(List.of("7000"), 60, 24), 201);
        assertThat(
                        jdbc.queryForObject(
                                "SELECT channel_id FROM camera_status_plan_target WHERE plan_id=?",
                                Long.class,
                                next.path("planId").asLong()))
                .isEqualTo(second.path("cameraId").asLong());
        verifyNoInteractions(worker);
    }

    @Test
    void representativeProfileFallsBackToStableEnabledIdWithoutMainOrDefault() throws Exception {
        var auth = admin();
        var camera = enabled(auth);
        jdbc.update(
                "UPDATE camera_channel SET default_preview_profile_id=NULL WHERE id=?",
                camera.path("cameraId").asLong());
        jdbc.update(
                "UPDATE camera_stream_profile SET usage_hint='UNKNOWN' WHERE channel_id=?",
                camera.path("cameraId").asLong());
        var plan = create(auth, camera, 60, 24);
        assertThat(
                        bean(CameraStatusPlanTargetMapper.class)
                                .selectList(null)
                                .getFirst()
                                .getProfileId())
                .isEqualTo(
                        jdbc.queryForObject(
                                "SELECT MIN(id) FROM camera_stream_profile WHERE channel_id=? AND enabled=TRUE",
                                Long.class,
                                camera.path("cameraId").asLong()));
        assertThat(plan.path("targetCount").asInt()).isEqualTo(1);
    }

    @Test
    void representativeQueryLimitsDevicesRatherThanTheirChannelCount() throws Exception {
        var auth = admin();
        var camera = enabled(auth);
        long source = camera.path("sourceId").asLong();
        jdbc.update("INSERT INTO camera_device(id,device_type) VALUES(7000,'NVR')");
        jdbc.update(
                "INSERT INTO camera_device_source(source_id,external_device_key,device_id) VALUES(?,'recorder',7000)",
                source);
        jdbc.update(
                "INSERT INTO camera_channel(id,source_id,device_id,name,lifecycle,mapping_origin) SELECT 10000+X,?,7000,'批量通道','ENABLED','MANUAL' FROM SYSTEM_RANGE(0,2099)",
                source);
        addFixtureGroup(7000L, camera.path("groupId").asLong());
        jdbc.update(
                "INSERT INTO camera_channel_source(source_id,external_channel_key,channel_id) SELECT ?,CONCAT('bulk-',X),10000+X FROM SYSTEM_RANGE(0,2099)",
                source);
        var rows =
                bean(CameraChannelMapper.class)
                        .statusRepresentatives(
                                List.of(
                                        7000L,
                                        Long.valueOf(
                                                deviceOfChannel(camera.path("cameraId").asText()))),
                                null,
                                new CameraAccessService.Visibility(true, 1L, List.of()),
                                2001);
        assertThat(rows).hasSize(2);
        assertThat(rows.getFirst().getId()).isEqualTo(10000L);
        assertThat(rows.getLast().getId()).isEqualTo(camera.path("cameraId").asLong());
        jdbc.update(
                "UPDATE camera_channel SET device_id=7000 WHERE id=?",
                camera.path("cameraId").asLong());
        long user =
                jdbc.queryForObject(
                        "SELECT id FROM sys_user WHERE username='CameraAdmin'", Long.class);
        jdbc.update("INSERT INTO camera_user_scope(user_id) VALUES(?)", user);
        jdbc.update(
                "INSERT INTO camera_user_device_grant(user_id,device_id) VALUES(?,?)",
                user,
                deviceOfChannel(camera.path("cameraId").asText()));
        var scoped =
                bean(CameraChannelMapper.class)
                        .statusRepresentatives(
                                List.of(7000L),
                                null,
                                new CameraAccessService.Visibility(false, user, List.of()),
                                2001);
        assertThat(scoped).hasSize(1);
        assertThat(scoped.getFirst().getId()).isEqualTo(camera.path("cameraId").asLong());
    }

    @Test
    void ordinaryUserCannotCreatePlanForHiddenTargetOrStopAnotherUsersPlan() throws Exception {
        var auth = admin();
        var camera = enabled(auth);
        var plan = create(auth, camera, 60, 1);
        String userId =
                write(post("/user"), auth, Map.of("username", "PlanUser"), 201).path("id").asText();
        jdbc.update(
                "UPDATE sys_user SET status=1,must_change_password=FALSE WHERE id=?",
                Long.valueOf(userId));
        jdbc.update(
                "INSERT INTO sys_role(id,code,name,status,version) VALUES(8922,'PATROL','巡检','ENABLED',0)");
        jdbc.update(
                "INSERT INTO sys_user_role(user_id,role_id) VALUES(?,8922)", Long.valueOf(userId));
        jdbc.update(
                "INSERT INTO sys_role_menu(role_id,menu_id) SELECT 8922,id FROM sys_menu WHERE type='PAGE' AND module_key='camera'");
        var ordinary = login("PlanUser", "Initial1!");
        assertThat(read("/camera-status/plans", ordinary)).isEmpty();
        assertThat(
                        write(
                                        post("/camera-status/plans/targets/preview"),
                                        ordinary,
                                        Map.of("scope", "ALL"),
                                        200)
                                .path("targets"))
                .isEmpty();
        write(
                post("/camera-status/plans/targets/preview"),
                ordinary,
                Map.of("scope", "PLAN", "planId", plan.path("planId").asText()),
                404);
        write(
                post("/camera-status/plans"),
                ordinary,
                input(List.of(deviceOfChannel(camera.path("cameraId").asText())), 60, 1),
                409);
        write(
                post("/camera-status/plans/" + plan.path("planId").asText() + "/stop"),
                ordinary,
                Map.of("version", "0"),
                404);
        write(
                put("/camera-scopes/users/" + userId),
                auth,
                Map.of(
                        "version",
                        "0",
                        "groupIds",
                        List.of(),
                        "deviceIds",
                        List.of(deviceOfChannel(camera.path("cameraId").asText()))),
                200);
        write(
                delete("/camera-status/plans/" + plan.path("planId").asText())
                        .header("If-Match", "\"0\""),
                ordinary,
                Map.of(),
                404);
        var own = create(ordinary, camera, 60, 1);
        assertThat(
                        write(
                                        post("/camera-status/plans/targets/preview"),
                                        ordinary,
                                        Map.of("scope", "ALL"),
                                        200)
                                .path("targets"))
                .hasSize(1);
        clock.value = Instant.parse(own.path("startAt").asText());
        scheduler.tick();
        var ownRequest =
                submitted.values().stream()
                        .filter(
                                request ->
                                        bean(CameraStatusCheckMapper.class)
                                                .selectById(request.checkId())
                                                .getPlanId()
                                                .equals(own.path("planId").asLong()))
                        .findFirst();
        // The other owner's target can have an earlier slot; the second tick claims ours.
        if (ownRequest.isEmpty()) {
            scheduler.tick();
            ownRequest =
                    submitted.values().stream()
                            .filter(
                                    request ->
                                            bean(CameraStatusCheckMapper.class)
                                                    .selectById(request.checkId())
                                                    .getPlanId()
                                                    .equals(own.path("planId").asLong()))
                            .findFirst();
        }
        var request = ownRequest.orElseThrow();
        request.beforeProbe().run();
        write(
                put("/camera-scopes/users/" + userId),
                auth,
                Map.of("version", "1", "groupIds", List.of(), "deviceIds", List.of()),
                200);
        futures.get(request.checkId())
                .complete(
                        new CameraProbeResult(
                                CameraProbeResult.Outcome.ACCESSIBLE,
                                "RTSP_DESCRIBE_OK",
                                200,
                                5,
                                null));
        assertThat(
                        bean(CameraStatusCheckMapper.class)
                                .selectById(request.checkId())
                                .getSnapshotApplied())
                .isFalse();
        assertThat(jdbc.queryForList("SELECT profile_id FROM camera_status_snapshot")).isEmpty();
    }

    private JsonNode enabled(Csrf auth) throws Exception {
        var camera = camera(auth, source(auth).path("sourceId").asText(), "巡检通道");
        long group =
                write(
                                post("/camera-groups"),
                                auth,
                                Map.of("name", "巡检区域-" + camera.path("cameraId").asText()),
                                201)
                        .path("groupId")
                        .asLong();
        setChannelPlacement(camera.path("cameraId").asLong(), group, "ENABLED");
        var detail =
                (com.fasterxml.jackson.databind.node.ObjectNode)
                        read("/cameras/" + camera.path("cameraId").asText(), auth);
        return detail.put("groupId", group);
    }

    @Test
    void previewBatchesAllAuthorizedDevicesAndDistinguishesConfigurationGaps() throws Exception {
        var auth = admin();
        var direct = enabled(auth);
        var missing = enabled(auth);
        var onvif = enabled(auth);
        var noProfile = enabled(auth);
        jdbc.update(
                "DELETE FROM camera_profile_locator WHERE source_id IN (?,?)",
                missing.path("sourceId").asLong(),
                onvif.path("sourceId").asLong());
        jdbc.update(
                "UPDATE camera_source SET adapter_type='ONVIF' WHERE id=?",
                onvif.path("sourceId").asLong());
        jdbc.update(
                "UPDATE camera_stream_profile SET enabled=FALSE WHERE channel_id=?",
                noProfile.path("cameraId").asLong());
        var preview =
                write(
                        post("/camera-status/plans/targets/preview"),
                        auth,
                        Map.of("scope", "ALL"),
                        200);
        assertThat(preview.path("limitExceeded").asBoolean()).isFalse();
        assertThat(preview.path("targets")).hasSize(4);
        assertThat(preview.path("totalCount").asLong()).isEqualTo(4);
        assertThat(preview.toString()).contains("LOCATOR_NOT_CONFIGURED", "PROFILE_NOT_CONFIGURED");
        var page =
                write(
                        post("/camera-status/plans/targets/preview"),
                        auth,
                        Map.of(
                                "scope",
                                "PAGE",
                                "deviceIds",
                                List.of(deviceOfChannel(direct.path("cameraId").asText()))),
                        200);
        assertThat(page.path("targets")).hasSize(1);
        assertThat(page.path("totalCount").asLong()).isEqualTo(4);
        assertThat(page.path("targets").get(0).path("reasonCode").isNull()).isTrue();
        assertThat(bean(CameraStatusPlanMapper.class).selectList(null)).isEmpty();
        assertThat(bean(CameraStatusCheckMapper.class).selectList(null)).isEmpty();
        verifyNoInteractions(worker);
    }

    @Test
    void previewReusesOwnedTaskScopeAndReportsUnavailableTargetsWithoutNetwork() throws Exception {
        var auth = admin();
        var camera = enabled(auth);
        var plan = create(auth, camera, 60, 1);
        var query = Map.of("scope", "PLAN", "planId", plan.path("planId").asText());
        var preview = write(post("/camera-status/plans/targets/preview"), auth, query, 200);
        assertThat(preview.path("targets").get(0).path("deviceId").asText())
                .isEqualTo(deviceOfChannel(camera.path("cameraId").asText()));
        jdbc.update(
                "UPDATE camera_channel SET lifecycle='DISABLED' WHERE id=?",
                camera.path("cameraId").asLong());
        preview = write(post("/camera-status/plans/targets/preview"), auth, query, 200);
        assertThat(preview.path("targets").get(0).path("reasonCode").asText())
                .isEqualTo("TARGET_UNAVAILABLE");
        verifyNoInteractions(worker);
    }

    @Test
    void allScopePreviewNeverSilentlyTruncatesAtTwoThousandDevices() throws Exception {
        var auth = admin();
        var camera = enabled(auth);
        jdbc.update(
                "INSERT INTO camera_device(id,lifecycle) SELECT 10000+X,'ENABLED' FROM SYSTEM_RANGE(0,1999)");
        jdbc.update(
                "INSERT INTO camera_channel(id,source_id,device_id,name,lifecycle,mapping_origin) SELECT 10000+X,?,10000+X,'模拟通道','ENABLED','MANUAL' FROM SYSTEM_RANGE(0,1999)",
                camera.path("sourceId").asLong());
        jdbc.update(
                "INSERT INTO camera_device_group(device_id,group_id) SELECT 10000+X,? FROM SYSTEM_RANGE(0,1999)",
                camera.path("groupId").asLong());
        jdbc.update(
                "INSERT INTO camera_channel_source(source_id,external_channel_key,channel_id) SELECT ?,CONCAT('bulk-',X),10000+X FROM SYSTEM_RANGE(0,1999)",
                camera.path("sourceId").asLong());
        var preview =
                write(
                        post("/camera-status/plans/targets/preview"),
                        auth,
                        Map.of("scope", "ALL"),
                        200);
        assertThat(preview.path("limitExceeded").asBoolean()).isTrue();
        assertThat(preview.path("targets")).isEmpty();
        verifyNoInteractions(worker);
    }

    @Test
    void previewValidatesScopeAndEmptyPageWithoutExpandingToAllDevices() throws Exception {
        var auth = admin();
        enabled(auth);
        var preview =
                write(
                        post("/camera-status/plans/targets/preview"),
                        auth,
                        Map.of("scope", "PAGE", "deviceIds", List.of()),
                        200);
        assertThat(preview.path("targets")).isEmpty();
        write(
                post("/camera-status/plans/targets/preview"),
                auth,
                Map.of("scope", "ALL", "deviceIds", List.of()),
                400);
        write(
                post("/camera-status/plans/targets/preview"),
                auth,
                Map.of("scope", "PAGE", "deviceIds", List.of("invalid")),
                400);
        write(post("/camera-status/plans/targets/preview"), auth, Map.of("scope", "INVALID"), 400);
        verifyNoInteractions(worker);
    }

    @Test
    void mixedMediaPlanUsesOfficialPlatformOnlineAndNeverCreatesAnRtspTarget() throws Exception {
        var auth = admin();
        var direct = enabled(auth);
        var platformSource =
                write(
                        post("/camera-sources"),
                        auth,
                        Map.of(
                                "clientRequestId",
                                requestId(),
                                "name",
                                "海康平台",
                                "adapterType",
                                "HIK_PLATFORM",
                                "networkPolicyKey",
                                "test",
                                "enabled",
                                true,
                                "credentials",
                                List.of(
                                        Map.of(
                                                "purpose",
                                                "PLATFORM_HTTP",
                                                "username",
                                                Map.of("action", "REPLACE", "value", "fixture-key"),
                                                "password",
                                                Map.of(
                                                        "action",
                                                        "REPLACE",
                                                        "value",
                                                        "fixture-secret"))),
                                "endpoints",
                                List.of(
                                        Map.of(
                                                "purpose",
                                                "PLATFORM_HTTP",
                                                "scheme",
                                                "https",
                                                "host",
                                                "10.0.1.8",
                                                "port",
                                                442,
                                                "basePath",
                                                "/artemis",
                                                "authMode",
                                                "DRIVER_NEGOTIATED",
                                                "credentialPurpose",
                                                "PLATFORM_HTTP",
                                                "tlsPolicy",
                                                "SYSTEM_CA"))),
                        201);
        long source = platformSource.path("sourceId").asLong();
        jdbc.update("INSERT INTO camera_device(id,lifecycle) VALUES(7001,'ENABLED')");
        jdbc.update(
                "INSERT INTO camera_channel(id,source_id,device_id,name,lifecycle,mapping_origin) VALUES(7001,?,7001,'平台相机','ENABLED','ADAPTER')",
                source);
        addFixtureGroup(7001L, direct.path("groupId").asLong());
        jdbc.update(
                "INSERT INTO camera_channel_source(source_id,external_channel_key,channel_id) VALUES(?,'camera-A',7001)",
                source);
        jdbc.update(
                "INSERT INTO camera_stream_profile(id,source_id,channel_id,external_profile_key,label,usage_hint,usage_origin,enabled) VALUES(7002,?,7001,'platform-main','平台主码流','MAIN','UNKNOWN',1)",
                source);
        new TransactionTemplate(bean(PlatformTransactionManager.class))
                .executeWithoutResult(
                        transaction ->
                                bean(CameraLocatorService.class)
                                        .createImported(
                                                source,
                                                7002,
                                                "camera-A",
                                                "platform-main",
                                                new com.streamfusion.platform.camera.driver.spi
                                                        .CameraAccessCatalog.Locator(
                                                        "HIK_PLATFORM", null, "camera-A", 0),
                                                554));
        var command =
                new HashMap<>(
                        input(
                                List.of("7001", deviceOfChannel(direct.path("cameraId").asText())),
                                60,
                                24));
        command.put("layer", "MEDIA");
        var plan = write(post("/camera-status/plans"), auth, command, 201);
        var inspected =
                bean(CameraRtspTargetService.class)
                        .inspect(
                                bean(CameraChannelMapper.class).selectById(7001L),
                                bean(CameraProfileMapper.class).selectById(7002L),
                                bean(CameraCryptoService.class).activeKeyId(),
                                () -> {});
        assertThat(inspected.target()).isNull();
        assertThat(inspected.blockingReasonCode()).isNull();
        write(
                post("/cameras/7001/status-checks"),
                auth,
                Map.of("clientRequestId", requestId(), "streamProfileId", "7002", "layer", "MEDIA"),
                409);
        clock.value = Instant.parse(plan.path("startAt").asText());
        scheduler.tick();
        var request = submitted.values().iterator().next();
        assertThat(request.layer()).isEqualTo(CameraStatusLayer.UPSTREAM);
        request.beforeProbe().run();
        when(platformApi.online(any(), eq("camera-A"))).thenReturn(1);
        var result =
                bean(CameraPlatformProbe.class)
                        .execute(
                                request.mediaProfile(),
                                request.authorization(),
                                System.nanoTime()
                                        + java.util.concurrent.TimeUnit.SECONDS.toNanos(5),
                                new RtspDescribeProbe.Cancellation());
        assertThat(result.reasonCode()).isEqualTo("PLATFORM_ONLINE");
        futures.get(request.checkId()).complete(result);
        assertThat(
                        jdbc.queryForObject(
                                "SELECT observation_value FROM camera_status_snapshot WHERE profile_id=7002 AND layer='UPSTREAM'",
                                String.class))
                .isEqualTo("ACCESSIBLE");
        var history = read("/cameras/7001/status-checks?streamProfileId=7002&layer=UPSTREAM", auth);
        assertThat(history.path("accessible").asInt()).isEqualTo(1);
        verify(platformApi).online(any(), eq("camera-A"));
        jdbc.update("UPDATE camera_source SET enabled=FALSE WHERE id=?", source);
        var disabledSourcePage = read("/camera-status/devices?layer=CONTROL&name=平台相机", auth);
        var upstream =
                disabledSourcePage.path("items").get(0).path("profiles").get(0).path("upstream");
        assertThat(upstream.path("canCheck").asBoolean()).isFalse();
        assertThat(upstream.path("blockingReasonCode").asText()).isEqualTo("SOURCE_DISABLED");
        assertThat(upstream.path("observation").path("value").asText()).isEqualTo("ACCESSIBLE");
        var management =
                read("/camera-devices/page?name=平台相机", auth)
                        .path("items")
                        .get(0)
                        .path("statusSummary");
        assertThat(management.path("checkedAt").isTextual()).isTrue();
        jdbc.update("UPDATE camera_source_endpoint SET port=443 WHERE source_id=?", source);
        assertThat(
                        read("/camera-status/devices?layer=CONTROL&name=平台相机", auth)
                                .path("items")
                                .get(0)
                                .path("profiles")
                                .get(0)
                                .path("upstream")
                                .path("freshness")
                                .asText())
                .isEqualTo("STALE");
        jdbc.update("UPDATE camera_source SET enabled=TRUE WHERE id=?", source);
        jdbc.update("UPDATE camera_source_endpoint SET port=442 WHERE source_id=?", source);
        clock.value = clock.value.plusSeconds(1800);
        scheduler.tick();
        assertThat(submitted.values()).anyMatch(value -> value.layer() == CameraStatusLayer.MEDIA);
    }

    @Test
    void twoThousandPlatformTargetsUseTwentySlotsAndKeepPerTargetFences() throws Exception {
        var auth = admin();
        var group = enabled(auth).path("groupId").asLong();
        long source = platformFixture(auth, group, 2000, 10000);
        var keys =
                java.util.stream.IntStream.range(0, 2000)
                        .mapToObj(i -> Long.toString(10000 + 2 * i))
                        .toList();
        var plan = write(post("/camera-status/plans"), auth, input(keys, 5, 1), 201);
        assertThat(plan.path("targetCount").asInt()).isEqualTo(2000);
        assertThat(
                        bean(CameraStatusPlanMapper.class)
                                .requestsPerMinute(
                                        LocalDateTime.ofInstant(
                                                clock.instant(), ZoneId.of("Asia/Shanghai")),
                                        List.of("HIK_PLATFORM"),
                                        CameraStreamProtocol.streamKinds(),
                                        100))
                .isEqualTo(4.0);
        var slots =
                jdbc.queryForList(
                        "SELECT next_at,COUNT(*) n FROM camera_status_plan_target GROUP BY next_at ORDER BY next_at");
        assertThat(slots).hasSize(20).allMatch(row -> ((Number) row.get("n")).intValue() == 100);
        clock.value = Instant.parse(plan.path("startAt").asText());
        scheduler.tick();
        scheduler.tick();
        assertThat(submitted).hasSize(100);
        verify(worker)
                .trySubmitBatch(
                        argThat(
                                batch ->
                                        batch.size() == 100
                                                && batch.stream()
                                                        .allMatch(r -> r.sourceId() == source)));
        var firstBatch =
                submitted.values().stream()
                        .sorted(
                                Comparator.comparingLong(
                                        CameraStatusWorker.Request::streamProfileId))
                        .toList();
        firstBatch.forEach(request -> request.beforeProbe().run());
        // A changed Profile must not poison the other 99 members or receive a stale fact.
        jdbc.update(
                "UPDATE camera_stream_profile SET enabled=0,version=version+1 WHERE id=?",
                firstBatch.getLast().streamProfileId());
        when(platformApi.onlineBatch(any(), anyList()))
                .thenAnswer(
                        call -> {
                            jdbc.update(
                                    "UPDATE camera_stream_profile SET enabled=0,version=version+1 WHERE id=?",
                                    firstBatch.get(1).streamProfileId());
                            List<String> codes = call.getArgument(1);
                            var results =
                                    new HashMap<
                                            String,
                                            com.streamfusion.platform.camera.driver.hikplatform
                                                    .HikPlatformApi.OnlineStatus>();
                            for (int i = 0; i < codes.size() - 1; i++)
                                results.put(
                                        codes.get(i),
                                        new com.streamfusion.platform.camera.driver.hikplatform
                                                .HikPlatformApi.OnlineStatus(i % 2, null));
                            return results;
                        });
        var result =
                bean(CameraPlatformProbe.class)
                        .executeBatch(
                                firstBatch.stream()
                                        .map(
                                                r ->
                                                        new CameraPlatformProbe.Target(
                                                                r.mediaProfile(),
                                                                r.authorization(),
                                                                System.nanoTime()
                                                                        + java.util.concurrent
                                                                                .TimeUnit.SECONDS
                                                                                .toNanos(10),
                                                                new RtspDescribeProbe
                                                                        .Cancellation()))
                                        .toList());
        for (int i = 0; i < firstBatch.size(); i++)
            futures.get(firstBatch.get(i).checkId()).complete(result.get(i));
        assertThat(
                        jdbc.queryForObject(
                                "SELECT COUNT(*) FROM camera_status_snapshot WHERE layer='UPSTREAM'",
                                Integer.class))
                .isEqualTo(97);
        assertThat(
                        jdbc.queryForObject(
                                "SELECT COUNT(*) FROM camera_status_check WHERE execution_state='SKIPPED'",
                                Integer.class))
                .isEqualTo(3);
        verify(platformApi).onlineBatch(any(), argThat(codes -> codes.size() == 99));
        verify(platformApi, never()).online(any(), anyString());

        clock.value = clock.value.plusSeconds(15);
        scheduler.tick();
        assertThat(submitted).hasSize(200);
        var secondBatch = submitted.values().stream().filter(r -> !firstBatch.contains(r)).toList();
        secondBatch.forEach(r -> r.beforeProbe().run());
        write(
                post("/camera-status/plans/" + plan.path("planId").asText() + "/stop"),
                auth,
                Map.of("version", "0"),
                200);
        secondBatch.forEach(
                r ->
                        futures.get(r.checkId())
                                .complete(
                                        new CameraProbeResult(
                                                CameraProbeResult.Outcome.ACCESSIBLE,
                                                "PLATFORM_ONLINE",
                                                0,
                                                1,
                                                null)));
        assertThat(
                        jdbc.queryForObject(
                                "SELECT COUNT(*) FROM camera_status_snapshot", Integer.class))
                .isEqualTo(97);
        assertThat(
                        jdbc.queryForObject(
                                "SELECT COUNT(*) FROM camera_status_check WHERE execution_state IN ('QUEUED','RUNNING')",
                                Integer.class))
                .isZero();
    }

    @Test
    void platformSourcesAreNeverCombinedAndAStoppedPlanResumesInBatches() throws Exception {
        var auth = admin();
        long group = enabled(auth).path("groupId").asLong();
        platformFixture(auth, group, 2, 10000);
        platformFixture(auth, group, 2, 20000);
        var plan =
                write(
                        post("/camera-status/plans"),
                        auth,
                        input(List.of("10000", "10002", "20000", "20002"), 5, 1),
                        201);
        clock.value = Instant.parse(plan.path("startAt").asText());
        scheduler.tick();
        assertThat(submitted).hasSize(2);
        assertThat(submitted.values().stream().map(CameraStatusWorker.Request::sourceId).distinct())
                .hasSize(1);
        write(
                post("/camera-status/plans/" + plan.path("planId").asText() + "/stop"),
                auth,
                Map.of("version", "0"),
                200);
        write(
                post("/camera-status/plans/" + plan.path("planId").asText() + "/resume"),
                auth,
                Map.of("version", "1"),
                200);
        assertThat(jdbc.queryForList("SELECT DISTINCT next_at FROM camera_status_plan_target"))
                .hasSize(2);
        clock.value = clock.value.plusSeconds(1);
        scheduler.tick();
        // Existing queued generation cannot be claimed after stop/resume.
        for (var old : new ArrayList<>(submitted.values())) {
            if (futures.get(old.checkId()).isDone()) continue;
            assertThatThrownBy(() -> old.beforeProbe().run())
                    .isInstanceOf(
                            com.streamfusion.platform.camera.driver.spi.CameraAdapterException
                                    .class);
            futures.get(old.checkId())
                    .complete(
                            new CameraProbeResult(
                                    CameraProbeResult.Outcome.NOT_EXECUTED,
                                    "CHECK_NO_LONGER_ACTIVE",
                                    0,
                                    0,
                                    null));
        }
        assertThat(jdbc.queryForList("SELECT * FROM camera_status_snapshot")).isEmpty();
        scheduler.tick();
        assertThat(submitted).hasSize(4);
        submitted.values().stream()
                .filter(r -> !futures.get(r.checkId()).isDone())
                .forEach(r -> r.beforeProbe().run());
    }

    @Test
    void busyPlatformSourceDoesNotHideOtherSourcesBehindTheDueScanLimit() throws Exception {
        var auth = admin();
        long group = enabled(auth).path("groupId").asLong();
        long busySource = platformFixture(auth, group, 200, 10000);
        long availableSource = platformFixture(auth, group, 1, 20000);
        for (int offset : List.of(0, 100)) {
            var keys =
                    java.util.stream.IntStream.range(offset, offset + 100)
                            .mapToObj(i -> Long.toString(10000 + 2 * i))
                            .toList();
            write(post("/camera-status/plans"), auth, input(keys, 5, 1), 201);
        }
        write(post("/camera-status/plans"), auth, input(List.of("20000"), 5, 1), 201);
        clock.value =
                jdbc.queryForObject(
                                "SELECT MAX(start_at) FROM camera_status_plan", LocalDateTime.class)
                        .atZone(ZoneId.of("Asia/Shanghai"))
                        .toInstant();
        scheduler.tick();
        assertThat(submitted).hasSize(100);
        assertThat(submitted.values()).allMatch(r -> r.sourceId() == busySource);
        // The next 100 due targets belong to the busy source; they must not hide this one.
        scheduler.tick();
        assertThat(submitted).hasSize(101);
        assertThat(submitted.values()).anyMatch(r -> r.sourceId() == availableSource);
        assertThat(
                        jdbc.queryForObject(
                                "SELECT COUNT(*) FROM camera_status_snapshot", Integer.class))
                .isZero();
    }

    @Test
    void expiredBatchMemberDoesNotSetTheTransportDeadlineForSurvivingMembers() throws Exception {
        var auth = admin();
        long group = enabled(auth).path("groupId").asLong();
        platformFixture(auth, group, 2, 10000);
        var profileMapper = bean(CameraProfileMapper.class);
        long expired = System.nanoTime() - java.util.concurrent.TimeUnit.SECONDS.toNanos(1);
        long live = System.nanoTime() + java.util.concurrent.TimeUnit.SECONDS.toNanos(10);
        var targetList =
                List.of(
                        new CameraPlatformProbe.Target(
                                profileMapper.selectById(10001L),
                                () -> {},
                                expired,
                                new RtspDescribeProbe.Cancellation()),
                        new CameraPlatformProbe.Target(
                                profileMapper.selectById(10003L),
                                () -> {},
                                live,
                                new RtspDescribeProbe.Cancellation()));
        when(platformApi.onlineBatch(any(), anyList()))
                .thenAnswer(
                        call -> {
                            com.streamfusion.platform.camera.driver.spi.CameraAccessContext
                                    context = call.getArgument(0);
                            assertThat(context.deadlineNanos()).isEqualTo(live);
                            context.checkAuthorization().run();
                            List<String> codes = call.getArgument(1);
                            return Map.of(
                                    codes.getFirst(),
                                    new com.streamfusion.platform.camera.driver.hikplatform
                                            .HikPlatformApi.OnlineStatus(1, null));
                        });
        var results = bean(CameraPlatformProbe.class).executeBatch(targetList);
        assertThat(results.getFirst().reasonCode()).isEqualTo("PLATFORM_STATUS_TIMEOUT");
        assertThat(results.getLast().reasonCode()).isEqualTo("PLATFORM_ONLINE");
        verify(platformApi).onlineBatch(any(), argThat(codes -> codes.size() == 1));
    }

    @Test
    void upstreamRequestHonorsTheConfiguredProbeTimeout() throws Exception {
        var auth = admin();
        long group = enabled(auth).path("groupId").asLong();
        platformFixture(auth, group, 1, 10000);
        var plan = write(post("/camera-status/plans"), auth, input(List.of("10000"), 5, 1), 201);
        var properties = bean(CameraStatusProperties.class);
        long previous = properties.getProbeTimeoutMs();
        try {
            properties.setProbeTimeoutMs(1000);
            clock.value = Instant.parse(plan.path("startAt").asText());
            scheduler.tick();
            assertThat(submitted.values())
                    .singleElement()
                    .satisfies(r -> assertThat(r.timeout()).isEqualTo(Duration.ofSeconds(1)));
        } finally {
            properties.setProbeTimeoutMs(previous);
        }
    }

    private long platformFixture(Csrf auth, long group, int count, int firstId) throws Exception {
        var source =
                write(
                                post("/camera-sources"),
                                auth,
                                Map.of(
                                        "clientRequestId",
                                        requestId(),
                                        "name",
                                        "批量平台" + firstId,
                                        "adapterType",
                                        "HIK_PLATFORM",
                                        "networkPolicyKey",
                                        "test",
                                        "enabled",
                                        true,
                                        "credentials",
                                        List.of(
                                                Map.of(
                                                        "purpose",
                                                        "PLATFORM_HTTP",
                                                        "username",
                                                        Map.of(
                                                                "action",
                                                                "REPLACE",
                                                                "value",
                                                                "fixture-key"),
                                                        "password",
                                                        Map.of(
                                                                "action",
                                                                "REPLACE",
                                                                "value",
                                                                "fixture-secret"))),
                                        "endpoints",
                                        List.of(
                                                Map.of(
                                                        "purpose",
                                                        "PLATFORM_HTTP",
                                                        "scheme",
                                                        "https",
                                                        "host",
                                                        "10.0.1.8",
                                                        "port",
                                                        442,
                                                        "basePath",
                                                        "/artemis",
                                                        "authMode",
                                                        "DRIVER_NEGOTIATED",
                                                        "credentialPurpose",
                                                        "PLATFORM_HTTP",
                                                        "tlsPolicy",
                                                        "SYSTEM_CA"))),
                                201)
                        .path("sourceId")
                        .asLong();
        new TransactionTemplate(bean(PlatformTransactionManager.class))
                .executeWithoutResult(
                        tx -> {
                            for (int i = 0; i < count; i++) {
                                long channel = firstId + 2L * i, profile = channel + 1;
                                String code = "camera-" + channel;
                                jdbc.update(
                                        "INSERT INTO camera_device(id,lifecycle) VALUES(?,'ENABLED')",
                                        channel);
                                jdbc.update(
                                        "INSERT INTO camera_channel(id,source_id,device_id,name,lifecycle,mapping_origin) VALUES(?,?,?,'批量相机','ENABLED','ADAPTER')",
                                        channel,
                                        source,
                                        channel);
                                addFixtureGroup(channel, group);
                                jdbc.update(
                                        "INSERT INTO camera_channel_source(source_id,external_channel_key,channel_id) VALUES(?,?,?)",
                                        source,
                                        code,
                                        channel);
                                jdbc.update(
                                        "INSERT INTO camera_stream_profile(id,source_id,channel_id,external_profile_key,label,usage_hint,usage_origin,enabled) VALUES(?,?,?,'main','主码流','MAIN','UNKNOWN',1)",
                                        profile,
                                        source,
                                        channel);
                                bean(CameraLocatorService.class)
                                        .createImported(
                                                source,
                                                profile,
                                                code,
                                                "main",
                                                new com.streamfusion.platform.camera.driver.spi
                                                        .CameraAccessCatalog.Locator(
                                                        "HIK_PLATFORM", null, code, 0),
                                                554);
                            }
                        });
        return source;
    }

    @Test
    void mediaPlansDispatchMediaAndResumeWithoutReplayingStoppedSlots() throws Exception {
        var auth = admin();
        var camera = enabled(auth);
        var command =
                new HashMap<>(
                        input(List.of(deviceOfChannel(camera.path("cameraId").asText())), 60, 24));
        command.put("layer", "MEDIA");
        command.put("dispatchMode", "POLLING");
        command.put("parallelism", 1);
        var plan = write(post("/camera-status/plans"), auth, command, 201);
        assertThat(plan.path("layer").asText()).isEqualTo("MEDIA");
        clock.value = Instant.parse(plan.path("startAt").asText());
        scheduler.tick();
        var request = submitted.values().iterator().next();
        assertThat(request.layer()).isEqualTo(CameraStatusLayer.MEDIA);
        assertThat(request.target()).isNull();
        request.beforeProbe().run();
        var stopped =
                write(
                        post("/camera-status/plans/" + plan.path("planId").asText() + "/stop"),
                        auth,
                        Map.of("version", "0"),
                        200);
        futures.get(request.checkId())
                .complete(
                        new CameraProbeResult(
                                CameraProbeResult.Outcome.ACCESSIBLE,
                                "MEDIA_RECEIVING",
                                0,
                                1,
                                null));
        assertThat(
                        bean(CameraStatusCheckMapper.class)
                                .selectById(request.checkId())
                                .getResultValue())
                .isNull();
        // HTTP commands use the application's real clock; align the controlled dispatcher with it.
        clock.value = Instant.now();
        var resumed =
                write(
                        post("/camera-status/plans/" + plan.path("planId").asText() + "/resume"),
                        auth,
                        Map.of("version", stopped.path("version").asText()),
                        200);
        assertThat(resumed.path("endAt")).isEqualTo(plan.path("endAt"));
        var target =
                bean(CameraStatusPlanTargetMapper.class)
                        .forPlan(plan.path("planId").asLong())
                        .getFirst();
        assertThat(target.getNextAt())
                .isAfter(LocalDateTime.ofInstant(clock.value, ZoneId.of("Asia/Shanghai")));
        scheduler.tick();
        assertThat(submitted).hasSize(1);
    }

    @Test
    void perPlanConcurrencyIncludesQueuedChecks() throws Exception {
        var auth = admin();
        var first = enabled(auth);
        var second = camera(auth, first.path("sourceId").asText(), "second");
        setChannelPlacement(
                second.path("cameraId").asLong(), first.path("groupId").asLong(), "ENABLED");
        var command =
                new HashMap<>(
                        input(
                                List.of(
                                        deviceOfChannel(first.path("cameraId").asText()),
                                        deviceOfChannel(second.path("cameraId").asText())),
                                60,
                                24));
        command.put("dispatchMode", "PARALLEL");
        command.put("parallelism", 2);
        var plan = write(post("/camera-status/plans"), auth, command, 201);
        clock.value = Instant.parse(plan.path("startAt").asText());
        jdbc.update(
                "UPDATE camera_status_plan_target SET next_at=?",
                LocalDateTime.ofInstant(clock.value, ZoneId.of("Asia/Shanghai")));
        scheduler.tick();
        scheduler.tick();
        assertThat(submitted).hasSize(2);
        assertThat(
                        bean(CameraStatusPlanMapper.class)
                                .pending(
                                        plan.path("planId").asLong(),
                                        LocalDateTime.ofInstant(
                                                clock.value, ZoneId.of("Asia/Shanghai"))))
                .isEqualTo(2);
    }

    @Test
    void groupScopeUsesStableDeviceRepresentativeAndReusedPlanKeepsItsTarget() throws Exception {
        var auth = admin();
        var first = enabled(auth);
        var second = camera(auth, first.path("sourceId").asText(), "同设备另一组通道");
        var secondGroup = write(post("/camera-groups"), auth, Map.of("name", "另外一组"), 201);
        long source = first.path("sourceId").asLong();
        jdbc.update("INSERT INTO camera_device(id,device_type) VALUES(7000,'NVR')");
        jdbc.update(
                "INSERT INTO camera_device_source(source_id,external_device_key,device_id) VALUES(?,'nvr',7000)",
                source);
        jdbc.update(
                "UPDATE camera_channel SET device_id=7000 WHERE id=?",
                first.path("cameraId").asLong());
        jdbc.update(
                "UPDATE camera_channel SET device_id=7000,lifecycle='ENABLED' WHERE id=?",
                second.path("cameraId").asLong());
        addFixtureGroup(7000L, secondGroup.path("groupId").asLong());
        var preview =
                write(
                        post("/camera-status/plans/targets/preview"),
                        auth,
                        Map.of(
                                "scope",
                                "GROUPS",
                                "groupIds",
                                List.of(secondGroup.path("groupId").asText())),
                        200);
        assertThat(preview.path("targets")).hasSize(1);
        assertThat(preview.path("targets").get(0).path("name").asText()).isEqualTo("设备 7000");
        assertThat(preview.path("targets").get(0).path("channelName"))
                .isEqualTo(first.path("name"));
        var command = new HashMap<>(input(List.of("7000"), 60, 24));
        command.put("groupIds", List.of(secondGroup.path("groupId").asText()));
        var plan = write(post("/camera-status/plans"), auth, command, 201);
        var reuse = new HashMap<>(input(List.of("7000"), 60, 24));
        reuse.put("planId", plan.path("planId").asText());
        var next = write(post("/camera-status/plans"), auth, reuse, 201);
        assertThat(
                        bean(CameraStatusPlanTargetMapper.class)
                                .forPlan(next.path("planId").asLong())
                                .getFirst()
                                .getChannelId())
                .isEqualTo(first.path("cameraId").asLong());
    }

    @Test
    void historyIsLayeredAndValidatesTheTimeWindowWithoutCallingAProbe() throws Exception {
        var auth = admin();
        var camera = enabled(auth);
        var plan = create(auth, camera, 60, 24);
        clock.value = Instant.parse(plan.path("startAt").asText());
        scheduler.tick();
        var request = submitted.values().iterator().next();
        request.beforeProbe().run();
        futures.get(request.checkId())
                .complete(
                        new CameraProbeResult(
                                CameraProbeResult.Outcome.ACCESSIBLE,
                                "RTSP_DESCRIBE_OK",
                                200,
                                5,
                                null));
        var url =
                "/cameras/"
                        + camera.path("cameraId").asText()
                        + "/status-checks?streamProfileId="
                        + request.streamProfileId();
        var history = read(url + "&layer=CONTROL", auth);
        assertThat(history.path("accessible").asInt()).isEqualTo(1);
        assertThat(history.path("items")).hasSize(1);
        assertThat(read(url + "&layer=MEDIA", auth).path("total").asInt()).isZero();
        mvc.perform(get(url + "&days=31").session(auth.session()))
                .andExpect(
                        org.springframework.test.web.servlet.result.MockMvcResultMatchers.status()
                                .isBadRequest());
        assertThat(submitted).hasSize(1);
    }

    @Test
    void selectedDeviceChannelAndProfileArePreviewedPersistedReusedAndDispatched()
            throws Exception {
        var auth = admin();
        var first = enabled(auth);
        var second = camera(auth, first.path("sourceId").asText(), "通道二");
        var otherGroup = write(post("/camera-groups"), auth, Map.of("name", "乙组"), 201);
        jdbc.update(
                "INSERT INTO camera_device(id,device_type,local_name) VALUES(7000,'NVR','厂区录像机')");
        jdbc.update(
                "INSERT INTO camera_device_source(source_id,external_device_key,device_id) VALUES(?,'recorder',7000)",
                first.path("sourceId").asLong());
        jdbc.update(
                "UPDATE camera_channel SET device_id=7000,lifecycle='ENABLED' WHERE source_id=?",
                first.path("sourceId").asLong());
        addFixtureGroup(7000L, first.path("groupId").asLong());
        setChannelPlacement(
                second.path("cameraId").asLong(), otherGroup.path("groupId").asLong(), null);
        String main =
                jdbc.queryForObject(
                                "SELECT id FROM camera_stream_profile WHERE channel_id=? AND usage_hint='MAIN'",
                                Long.class,
                                second.path("cameraId").asLong())
                        .toString();
        var defaultIds =
                jdbc.queryForList(
                        "SELECT id,default_preview_profile_id FROM camera_channel ORDER BY id");
        var selection =
                Map.of(
                        "deviceId",
                        "7000",
                        "channelId",
                        second.path("cameraId").asText(),
                        "streamProfileId",
                        main);
        var query =
                Map.of(
                        "scope",
                        "PAGE",
                        "deviceIds",
                        List.of("7000"),
                        "targetSelections",
                        List.of(selection));
        var preview =
                write(post("/camera-status/plans/targets/preview"), auth, query, 200)
                        .path("targets")
                        .get(0);
        assertThat(preview.path("name").asText()).isEqualTo("厂区录像机");
        assertThat(preview.path("channelId")).isEqualTo(second.path("cameraId"));
        assertThat(preview.path("streamProfileId").asText()).isEqualTo(main);
        assertThat(preview.path("videoSupported").asBoolean()).isTrue();
        assertThat(preview.path("groupIds")).hasSize(2);
        assertThat(preview.path("groupIds").toString())
                .contains(first.path("groupId").asText(), otherGroup.path("groupId").asText());
        var command = new HashMap<>(input(List.of("7000"), 60, 24));
        command.put("targetSelections", List.of(selection));
        command.put("checkVideo", true);
        var plan = write(post("/camera-status/plans"), auth, command, 201);
        assertThat(write(post("/camera-status/plans"), auth, command, 201).path("planId"))
                .isEqualTo(plan.path("planId"));
        var target =
                bean(CameraStatusPlanTargetMapper.class)
                        .forPlan(plan.path("planId").asLong())
                        .getFirst();
        assertThat(target.getChannelId()).isEqualTo(second.path("cameraId").asLong());
        assertThat(target.getProfileId()).isEqualTo(Long.valueOf(main));
        command.put(
                "targetSelections",
                List.of(
                        Map.of(
                                "deviceId",
                                "7000",
                                "channelId",
                                first.path("cameraId").asText(),
                                "streamProfileId",
                                first.path("profiles").get(0).path("streamProfileId").asText())));
        write(post("/camera-status/plans"), auth, command, 409);
        var reused =
                write(
                                post("/camera-status/plans/targets/preview"),
                                auth,
                                Map.of("scope", "PLAN", "planId", plan.path("planId").asText()),
                                200)
                        .path("targets")
                        .get(0);
        assertThat(reused.path("channelId")).isEqualTo(preview.path("channelId"));
        assertThat(reused.path("streamProfileId")).isEqualTo(preview.path("streamProfileId"));
        var reuse = new HashMap<>(input(List.of("7000"), 60, 24));
        reuse.put("planId", plan.path("planId").asText());
        var copied = write(post("/camera-status/plans"), auth, reuse, 201);
        assertThat(
                        bean(CameraStatusPlanTargetMapper.class)
                                .forPlan(copied.path("planId").asLong())
                                .getFirst()
                                .getProfileId())
                .isEqualTo(Long.valueOf(main));
        write(
                post("/camera-status/plans/" + copied.path("planId").asText() + "/stop"),
                auth,
                Map.of("version", copied.path("version").asText()),
                200);
        assertThat(
                        jdbc.queryForList(
                                "SELECT id,default_preview_profile_id FROM camera_channel ORDER BY id"))
                .isEqualTo(defaultIds);
        clock.value = Instant.parse(plan.path("startAt").asText());
        scheduler.tick();
        assertThat(submitted).hasSize(1);
        var request = submitted.values().iterator().next();
        assertThat(requestCamera(request)).isEqualTo(second.path("cameraId").asLong());
        assertThat(request.streamProfileId()).isEqualTo(Long.valueOf(main));
        completeConnection(request, CameraProbeResult.Outcome.ACCESSIBLE);
        scheduler.tick();
        var media =
                submitted.values().stream()
                        .filter(r -> r.layer() == CameraStatusLayer.MEDIA)
                        .findFirst()
                        .orElseThrow();
        assertThat(requestCamera(media)).isEqualTo(second.path("cameraId").asLong());
        assertThat(media.streamProfileId()).isEqualTo(Long.valueOf(main));
    }

    @Test
    void selectedTargetsRejectCrossDeviceCrossChannelDisabledAndDuplicateProfiles()
            throws Exception {
        var auth = admin();
        var first = enabled(auth);
        var other = enabled(auth);
        String key = deviceOfChannel(first.path("cameraId").asText());
        String firstProfile = first.path("profiles").get(0).path("streamProfileId").asText();
        String otherProfile = other.path("profiles").get(0).path("streamProfileId").asText();
        var query = new HashMap<String, Object>(Map.of("scope", "PAGE", "deviceIds", List.of(key)));
        var command = new HashMap<>(input(List.of(key), 60, 24));
        var wrongDevice =
                List.of(
                        Map.of(
                                "deviceId",
                                key,
                                "channelId",
                                other.path("cameraId").asText(),
                                "streamProfileId",
                                otherProfile));
        query.put("targetSelections", wrongDevice);
        command.put("targetSelections", wrongDevice);
        write(post("/camera-status/plans/targets/preview"), auth, query, 404);
        write(post("/camera-status/plans"), auth, command, 404);
        var wrongProfile =
                List.of(
                        Map.of(
                                "deviceId",
                                key,
                                "channelId",
                                first.path("cameraId").asText(),
                                "streamProfileId",
                                otherProfile));
        query.put("targetSelections", wrongProfile);
        command.put("targetSelections", wrongProfile);
        write(post("/camera-status/plans/targets/preview"), auth, query, 409);
        write(post("/camera-status/plans"), auth, command, 409);
        var selected =
                Map.of(
                        "deviceId",
                        key,
                        "channelId",
                        first.path("cameraId").asText(),
                        "streamProfileId",
                        firstProfile);
        query.put("targetSelections", List.of(selected, selected));
        write(post("/camera-status/plans/targets/preview"), auth, query, 400);
        query.put("targetSelections", List.of(selected));
        command.put("targetSelections", List.of(selected));
        jdbc.update(
                "UPDATE camera_stream_profile SET enabled=FALSE WHERE id=?",
                Long.valueOf(firstProfile));
        write(post("/camera-status/plans/targets/preview"), auth, query, 409);
        write(post("/camera-status/plans"), auth, command, 409);
        jdbc.update(
                "UPDATE camera_channel SET lifecycle='DISABLED' WHERE id=?",
                first.path("cameraId").asLong());
        write(post("/camera-status/plans/targets/preview"), auth, query, 404);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM camera_status_plan", Integer.class))
                .isZero();
        verifyNoInteractions(worker);
    }

    @Test
    void deletingActivePlanRemovesTargetsButPreservesHistoryAndPreventsFurtherDispatch()
            throws Exception {
        var auth = admin();
        var camera = enabled(auth);
        var body =
                new HashMap<>(
                        input(List.of(deviceOfChannel(camera.path("cameraId").asText())), 60, 24));
        body.put("checkVideo", true);
        var plan = write(post("/camera-status/plans"), auth, body, 201);
        clock.value = Instant.parse(plan.path("startAt").asText());
        scheduler.tick();
        var request = submitted.values().iterator().next();
        completeConnection(request, CameraProbeResult.Outcome.ACCESSIBLE);
        long factCount =
                jdbc.queryForObject("SELECT COUNT(*) FROM camera_status_snapshot", Long.class);
        assertThat(factCount).isPositive();
        write(
                delete("/camera-status/plans/" + plan.path("planId").asText())
                        .header("If-Match", "\"0\""),
                auth,
                Map.of(),
                200);
        assertThat(read("/camera-status/plans", auth)).isEmpty();
        assertThat(
                        jdbc.queryForObject(
                                "SELECT COUNT(*) FROM camera_status_plan_target", Long.class))
                .isZero();
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM camera_status_check", Long.class))
                .isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM camera_status_snapshot", Long.class))
                .isEqualTo(factCount);
        assertThat(
                        jdbc.queryForObject(
                                "SELECT COUNT(*) FROM sys_operation_log WHERE action='CAMERA_STATUS_PLAN_DELETE'",
                                Long.class))
                .isOne();
        scheduler.tick();
        clock.value = clock.value.plusSeconds(3600);
        scheduler.tick();
        assertThat(submitted).hasSize(1); // No connection-to-video hand-off after deletion.
        write(
                post("/camera-status/plans/" + plan.path("planId").asText() + "/resume"),
                auth,
                Map.of("version", "0"),
                404);
    }

    @Test
    void deletingPlanFencesAlreadyQueuedAndRunningChecks() throws Exception {
        var auth = admin();
        var first = enabled(auth);
        var second = enabled(auth);
        var queued = create(auth, first, 60, 24);
        var running = create(auth, second, 60, 24);
        clock.value = Instant.parse(running.path("startAt").asText());
        scheduler.tick();
        assertThat(submitted).hasSize(2);
        var active =
                submitted.values().stream()
                        .filter(r -> requestCamera(r) == second.path("cameraId").asLong())
                        .findFirst()
                        .orElseThrow();
        active.beforeProbe().run();
        for (var plan : List.of(queued, running))
            write(
                    delete("/camera-status/plans/" + plan.path("planId").asText())
                            .header("If-Match", "\"0\""),
                    auth,
                    Map.of(),
                    200);
        var waiting =
                submitted.values().stream()
                        .filter(r -> r.checkId() != active.checkId())
                        .findFirst()
                        .orElseThrow();
        assertThatThrownBy(waiting.beforeProbe()::run)
                .isInstanceOf(
                        com.streamfusion.platform.camera.driver.spi.CameraAdapterException.class);
        futures.get(active.checkId())
                .complete(
                        new CameraProbeResult(
                                CameraProbeResult.Outcome.ACCESSIBLE,
                                "RTSP_DESCRIBE_OK",
                                200,
                                5,
                                null));
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM camera_status_snapshot", Long.class))
                .isZero();
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM camera_status_check", Long.class))
                .isEqualTo(2);
        assertThat(jdbc.queryForList("SELECT reason_code FROM camera_status_check"))
                .allSatisfy(
                        row ->
                                assertThat(row.get("reason_code"))
                                        .isEqualTo("PLAN_NO_LONGER_ACTIVE"));
    }

    @Test
    void deleteRequiresCurrentVersionAndCanRemoveStoppedOrExpiredOwnedPlans() throws Exception {
        var auth = admin();
        var camera = enabled(auth);
        for (String state : List.of("STOPPED", "EXPIRED")) {
            var plan = create(auth, camera, 60, 24);
            var url = "/camera-status/plans/" + plan.path("planId").asText();
            write(delete(url), auth, Map.of(), 428);
            write(delete(url).header("If-Match", "0"), auth, Map.of(), 400);
            jdbc.update(
                    "UPDATE camera_status_plan SET state=?,version=1 WHERE id=?",
                    state,
                    plan.path("planId").asLong());
            write(delete(url).header("If-Match", "\"0\""), auth, Map.of(), 409);
            assertThat(
                            jdbc.queryForObject(
                                    "SELECT COUNT(*) FROM camera_status_plan_target WHERE plan_id=?",
                                    Long.class,
                                    plan.path("planId").asLong()))
                    .isOne();
            write(delete(url).header("If-Match", "\"1\""), auth, Map.of(), 200);
            write(delete(url).header("If-Match", "\"1\""), auth, Map.of(), 404);
        }
        verifyNoInteractions(worker);
    }

    @Test
    void planNameIsPersistedTrimmedAndValidated() throws Exception {
        var auth = admin();
        var camera = enabled(auth);
        var keys = List.of(deviceOfChannel(camera.path("cameraId").asText()));
        var body = new HashMap<>(input(keys, 60, 24));
        body.put("name", "  夜间厂区巡检  ");
        var created = write(post("/camera-status/plans"), auth, body, 201);
        assertThat(created.path("name").asText()).isEqualTo("夜间厂区巡检");
        assertThat(write(post("/camera-status/plans"), auth, body, 201).path("planId"))
                .isEqualTo(created.path("planId"));
        var changedName = new HashMap<>(body);
        changedName.put("name", "其他任务名称");
        write(post("/camera-status/plans"), auth, changedName, 409);
        var listed = read("/camera-status/plans", auth);
        assertThat(listed.get(0).path("name").asText()).isEqualTo("夜间厂区巡检");
        var blankName = new HashMap<>(input(keys, 60, 24));
        blankName.put("name", "   ");
        write(post("/camera-status/plans"), auth, blankName, 400);
        var longName = new HashMap<>(input(keys, 60, 24));
        longName.put("name", "名".repeat(81));
        write(post("/camera-status/plans"), auth, longName, 400);
    }

    private Map<String, Object> input(List<String> keys, int interval, int hours) {
        return Map.of(
                "clientRequestId",
                requestId(),
                "deviceIds",
                keys,
                "intervalMinutes",
                interval,
                "durationHours",
                hours);
    }

    private JsonNode create(Csrf auth, JsonNode camera, int interval, int hours) throws Exception {
        return write(
                post("/camera-status/plans"),
                auth,
                input(List.of(deviceOfChannel(camera.path("cameraId").asText())), interval, hours),
                201);
    }

    private <T> T bean(Class<T> type) {
        return context.getBean(type);
    }

    private long requestCamera(CameraStatusWorker.Request request) {
        return bean(CameraStatusCheckMapper.class).selectById(request.checkId()).getCameraId();
    }

    private static final class MutableClock extends Clock {
        Instant value = Instant.now();

        @Override
        public ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return this;
        }

        @Override
        public Instant instant() {
            return value;
        }
    }
}
