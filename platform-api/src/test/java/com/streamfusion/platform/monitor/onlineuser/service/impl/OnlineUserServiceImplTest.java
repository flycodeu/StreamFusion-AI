package com.streamfusion.platform.monitor.onlineuser.service.impl;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doNothing;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.streamfusion.platform.audit.pojo.dto.AuditContextDto;
import com.streamfusion.platform.audit.service.AuditService;
import com.streamfusion.platform.common.exception.BusinessException;
import com.streamfusion.platform.common.exception.ErrorCode;
import com.streamfusion.platform.common.util.PlatformTime;
import com.streamfusion.platform.monitor.loginrecord.service.LoginRecordService;
import com.streamfusion.platform.monitor.onlineuser.mapper.OnlineUserMapper;
import com.streamfusion.platform.monitor.onlineuser.mapper.OnlineUserMapper.OnlineUserRow;
import com.streamfusion.platform.monitor.onlineuser.pojo.dto.BatchForceLogoutDto;
import com.streamfusion.platform.monitor.onlineuser.pojo.dto.OnlineUserQueryDto;
import com.streamfusion.platform.system.access.pojo.dto.UserRoleAssignmentDto;
import com.streamfusion.platform.system.access.service.AccessService;
import com.streamfusion.platform.system.access.service.AccessWriteLock;
import com.streamfusion.platform.system.auth.security.ModuleAuthorizationService;
import com.streamfusion.platform.system.auth.service.CurrentUserService;
import com.streamfusion.platform.system.department.service.DepartmentService;
import com.streamfusion.platform.system.user.pojo.entity.UserEntity;
import com.streamfusion.platform.system.user.pojo.vo.DepartmentVo;
import com.streamfusion.platform.system.user.service.UserService;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class OnlineUserServiceImplTest {
    private final Clock clock =
            Clock.fixed(Instant.parse("2026-12-04T12:00:00Z"), PlatformTime.ZONE);

    @Test
    void pageAggregatesDepartmentsAndSuperAdminFlagsAndDisablesSelfOrSuperAdminForceLogout() {
        var mapper = mock(OnlineUserMapper.class);
        var currentUser = mock(CurrentUserService.class);
        var access = mock(AccessService.class);
        var departments = mock(DepartmentService.class);
        var moduleAuth = mock(ModuleAuthorizationService.class);
        var executor = mock(OnlineUserForceLogoutExecutor.class);

        var actor = new UserEntity();
        actor.setId(10L);
        when(currentUser.requireNormal()).thenReturn(actor);
        when(mapper.countOnline(any(), any(), any(), any())).thenReturn(2L);

        var selfRow = row(101L, 10L, "admin", "管理员", 3L, "127.0.0.1");
        var opRow = row(102L, 20L, "operator", "运维员", 5L, "10.0.0.8");
        when(mapper.selectOnlinePage(any(), any(), any(), any(), anyLong(), anyInt()))
                .thenReturn(List.of(selfRow, opRow));
        when(departments.forUsers(List.of(10L, 20L)))
                .thenReturn(Map.of(20L, List.of(new DepartmentVo("2002", "研发部门"))));
        when(access.findRolesForUsers(List.of(10L, 20L)))
                .thenReturn(List.of(new UserRoleAssignmentDto(10L, "1", "SUPER_ADMIN", "超级管理员")));

        var service =
                new OnlineUserServiceImpl(
                        mapper, currentUser, access, departments, moduleAuth, executor, clock);
        var page = service.page(new OnlineUserQueryDto());

        assertThat(page.getTotal()).isEqualTo(2L);
        assertThat(page.getItems()).hasSize(2);
        assertThat(page.getItems().get(0).isCurrentUser()).isTrue();
        assertThat(page.getItems().get(0).isSuperAdmin()).isTrue();
        assertThat(page.getItems().get(0).canForceLogout()).isFalse();
        assertThat(page.getItems().get(1).isCurrentUser()).isFalse();
        assertThat(page.getItems().get(1).canForceLogout()).isTrue();
        assertThat(page.getItems().get(1).departments()).hasSize(1);
        assertThat(page.getItems().get(1).durationSeconds()).isEqualTo(300L);
    }

    @Test
    void batchForceLogoutCollectsPerUserOutcomesAndRejectsDuplicates() {
        var mapper = mock(OnlineUserMapper.class);
        var currentUser = mock(CurrentUserService.class);
        var access = mock(AccessService.class);
        var departments = mock(DepartmentService.class);
        var moduleAuth = mock(ModuleAuthorizationService.class);
        var executor = mock(OnlineUserForceLogoutExecutor.class);

        var actor = new UserEntity();
        actor.setId(10L);
        when(currentUser.requireNormal()).thenReturn(actor);
        var ctx = new AuditContextDto("127.0.0.1", "Test");

        doNothing().when(executor).execute(10L, 20L, 5L, ctx);
        doThrow(BusinessException.error(ErrorCode.PROTECTED_ACCOUNT))
                .when(executor)
                .execute(10L, 1L, 0L, ctx);

        var service =
                new OnlineUserServiceImpl(
                        mapper, currentUser, access, departments, moduleAuth, executor, clock);

        var dto = new BatchForceLogoutDto();
        var item1 = new BatchForceLogoutDto.TargetItem();
        item1.setUserId("20");
        item1.setVersion("5");
        var item2 = new BatchForceLogoutDto.TargetItem();
        item2.setUserId("1");
        item2.setVersion("0");
        dto.setItems(List.of(item1, item2));

        var result = service.batchForceLogout(dto, ctx);
        assertThat(result.succeededUserIds()).containsExactly("20");
        assertThat(result.failedItems()).hasSize(1);
        assertThat(result.failedItems().get(0).code()).isEqualTo("PROTECTED_ACCOUNT");

        var duplicateDto = new BatchForceLogoutDto();
        duplicateDto.setItems(List.of(item1, item1));
        assertThatThrownBy(() -> service.batchForceLogout(duplicateDto, ctx))
                .isInstanceOfSatisfying(
                        BusinessException.class,
                        ex -> assertThat(ex.code()).isEqualTo(ErrorCode.VALIDATION_ERROR));
    }

    @Test
    void executorRejectsSelfOrSuperAdminAndEndsOrdinarySession() {
        var coordination = mock(AccessWriteLock.class);
        var access = mock(AccessService.class);
        var moduleAuth = mock(ModuleAuthorizationService.class);
        var users = mock(UserService.class);
        var loginRecords = mock(LoginRecordService.class);
        var audit = mock(AuditService.class);

        when(coordination.acquire()).thenReturn(true);
        var self = new UserEntity();
        self.setId(10L);
        self.setVersion(1L);
        when(users.lockById(10L)).thenReturn(self);

        var ordinary = new UserEntity();
        ordinary.setId(20L);
        ordinary.setUsername("operator");
        ordinary.setNickname("运维");
        ordinary.setVersion(3L);
        when(users.lockById(20L)).thenReturn(ordinary);
        when(access.isSuperAdmin(20L)).thenReturn(false);
        when(users.forceLogout(eq(20L), eq(3L), eq(10L), any())).thenReturn(1);

        var executor =
                new OnlineUserForceLogoutExecutor(
                        coordination, access, moduleAuth, users, loginRecords, audit, clock);
        var ctx = new AuditContextDto("127.0.0.1", "Test");

        assertThatThrownBy(() -> executor.execute(10L, 10L, 1L, ctx))
                .isInstanceOfSatisfying(
                        BusinessException.class,
                        ex -> assertThat(ex.code()).isEqualTo(ErrorCode.PROTECTED_ACCOUNT));

        executor.execute(10L, 20L, 3L, ctx);
        verify(loginRecords).endAll(20L, "FORCED_LOGOUT");
        verify(audit)
                .record(
                        eq(10L),
                        eq("USER"),
                        eq(20L),
                        eq("USER_FORCE_LOGOUT"),
                        eq("SUCCESS"),
                        any(),
                        eq(ctx),
                        any());
    }

    private static OnlineUserRow row(
            long recordId, long userId, String username, String nickname, long version, String ip) {
        var row = new OnlineUserRow();
        row.setRecordId(recordId);
        row.setUserId(userId);
        row.setUsername(username);
        row.setNickname(nickname);
        row.setUserVersion(version);
        row.setSourceIp(ip);
        row.setRegionType("PRIVATE");
        row.setRegion("内网地址");
        row.setBrowser("Chrome");
        row.setOs("Windows");
        row.setLoginAt(LocalDateTime.of(2026, 12, 4, 19, 55, 0));
        row.setLastActivityAt(LocalDateTime.of(2026, 12, 4, 20, 0, 0));
        return row;
    }
}
