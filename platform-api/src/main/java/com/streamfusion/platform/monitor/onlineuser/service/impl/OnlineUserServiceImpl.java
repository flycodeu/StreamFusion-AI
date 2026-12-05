package com.streamfusion.platform.monitor.onlineuser.service.impl;

import com.streamfusion.platform.audit.pojo.dto.AuditContextDto;
import com.streamfusion.platform.common.exception.BusinessException;
import com.streamfusion.platform.common.exception.ErrorCode;
import com.streamfusion.platform.common.exception.details.ValidationDetails;
import com.streamfusion.platform.common.pojo.dto.PageQueryDto;
import com.streamfusion.platform.common.pojo.vo.PageResultVo;
import com.streamfusion.platform.common.util.PlatformTime;
import com.streamfusion.platform.common.util.SqlPatterns;
import com.streamfusion.platform.common.validation.DecimalInput;
import com.streamfusion.platform.monitor.onlineuser.mapper.OnlineUserMapper;
import com.streamfusion.platform.monitor.onlineuser.mapper.OnlineUserMapper.OnlineUserRow;
import com.streamfusion.platform.monitor.onlineuser.pojo.dto.BatchForceLogoutDto;
import com.streamfusion.platform.monitor.onlineuser.pojo.dto.OnlineUserQueryDto;
import com.streamfusion.platform.monitor.onlineuser.pojo.vo.BatchForceLogoutResultVo;
import com.streamfusion.platform.monitor.onlineuser.pojo.vo.OnlineUserVo;
import com.streamfusion.platform.monitor.onlineuser.service.OnlineUserService;
import com.streamfusion.platform.system.access.pojo.dto.UserRoleAssignmentDto;
import com.streamfusion.platform.system.access.service.AccessService;
import com.streamfusion.platform.system.auth.security.ModuleAuthorizationService;
import com.streamfusion.platform.system.auth.service.CurrentUserService;
import com.streamfusion.platform.system.department.service.DepartmentService;
import com.streamfusion.platform.system.user.pojo.vo.DepartmentVo;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
public class OnlineUserServiceImpl implements OnlineUserService {
    private static final int MAX_BATCH_SIZE = 50;
    private static final Set<String> REGION_TYPES =
            Set.of("LOOPBACK", "PRIVATE", "LINK_LOCAL", "LOCAL_NETWORK", "PUBLIC", "UNKNOWN");

    private final OnlineUserMapper mapper;
    private final CurrentUserService currentUser;
    private final AccessService access;
    private final DepartmentService departments;
    private final ModuleAuthorizationService moduleAuthorization;
    private final OnlineUserForceLogoutExecutor forceLogoutExecutor;
    private final Clock clock;

    @Override
    @Transactional(readOnly = true)
    public PageResultVo<OnlineUserVo> page(OnlineUserQueryDto input) {
        OnlineUserQueryDto query = input == null ? new OnlineUserQueryDto() : input;
        if (query.getPage() < 1) throw invalid("page");
        if (query.getSize() < 1 || query.getSize() > PageQueryDto.MAX_SIZE) {
            throw invalid("size");
        }
        String keywordPattern =
                SqlPatterns.containsPattern(cleanText(query.getKeyword(), 64, "keyword"));
        String sourceIpPattern =
                SqlPatterns.containsPattern(cleanText(query.getSourceIp(), 45, "sourceIp"));
        String regionType = normalizeRegionType(query.getRegionType());

        long actorId = currentUser.requireNormal().getId();
        LocalDateTime now = PlatformTime.now(clock);
        long total = mapper.countOnline(now, keywordPattern, sourceIpPattern, regionType);
        if (total == 0) {
            return new PageResultVo<>(List.of(), query.getPage(), query.getSize(), 0L);
        }
        long offset = (long) (query.getPage() - 1) * query.getSize();
        List<OnlineUserRow> rows =
                offset >= total
                        ? List.of()
                        : mapper.selectOnlinePage(
                                now,
                                keywordPattern,
                                sourceIpPattern,
                                regionType,
                                offset,
                                query.getSize());
        if (rows.isEmpty()) {
            return new PageResultVo<>(List.of(), query.getPage(), query.getSize(), total);
        }

        List<Long> userIds = rows.stream().map(OnlineUserRow::getUserId).distinct().toList();
        Map<Long, List<DepartmentVo>> userDepartments = departments.forUsers(userIds);
        Set<Long> superAdminIds =
                access.findRolesForUsers(userIds).stream()
                        .filter(role -> "SUPER_ADMIN".equals(role.getCode()))
                        .map(UserRoleAssignmentDto::getUserId)
                        .collect(Collectors.toSet());

        List<OnlineUserVo> items =
                rows.stream()
                        .map(
                                row ->
                                        toVo(
                                                row,
                                                actorId,
                                                superAdminIds.contains(row.getUserId()),
                                                userDepartments.getOrDefault(
                                                        row.getUserId(), List.of())))
                        .toList();
        return new PageResultVo<>(items, query.getPage(), query.getSize(), total);
    }

    @Override
    public void forceLogout(String userId, String version, AuditContextDto context) {
        long targetUserId = DecimalInput.id(userId, "userId");
        long parsedVersion = DecimalInput.version(version, "version");
        long actorId = currentUser.requireNormal().getId();
        forceLogoutExecutor.execute(actorId, targetUserId, parsedVersion, context);
    }

    @Override
    public BatchForceLogoutResultVo batchForceLogout(
            BatchForceLogoutDto input, AuditContextDto context) {
        if (input == null || input.getItems() == null || input.getItems().isEmpty()) {
            throw invalid("items");
        }
        if (input.getItems().size() > MAX_BATCH_SIZE) {
            throw invalid("items");
        }

        record ParsedTarget(long userId, long version) {}
        List<ParsedTarget> parsed = new ArrayList<>(input.getItems().size());
        Set<Long> seenUserIds = new HashSet<>();
        for (BatchForceLogoutDto.TargetItem item : input.getItems()) {
            if (item == null) throw invalid("items");
            long uid = DecimalInput.id(item.getUserId(), "userId");
            long ver = DecimalInput.version(item.getVersion(), "version");
            if (!seenUserIds.add(uid)) {
                throw invalid("items");
            }
            parsed.add(new ParsedTarget(uid, ver));
        }

        long actorId = currentUser.requireNormal().getId();
        moduleAuthorization.recheckCurrentRequest(actorId);

        List<String> succeeded = new ArrayList<>();
        List<BatchForceLogoutResultVo.FailedItem> failed = new ArrayList<>();
        for (ParsedTarget target : parsed) {
            String targetIdText = Long.toString(target.userId());
            try {
                forceLogoutExecutor.execute(actorId, target.userId(), target.version(), context);
                succeeded.add(targetIdText);
            } catch (BusinessException ex) {
                failed.add(
                        new BatchForceLogoutResultVo.FailedItem(
                                targetIdText, ex.code().name(), ex.code().message()));
            }
        }
        return new BatchForceLogoutResultVo(List.copyOf(succeeded), List.copyOf(failed));
    }

    private static OnlineUserVo toVo(
            OnlineUserRow row,
            long actorId,
            boolean isSuperAdmin,
            List<DepartmentVo> userDepartments) {
        Instant loginAt = PlatformTime.toInstant(row.getLoginAt());
        Instant lastActivityAt = PlatformTime.toInstant(row.getLastActivityAt());
        long duration =
                loginAt != null && lastActivityAt != null
                        ? Math.max(0L, Duration.between(loginAt, lastActivityAt).toSeconds())
                        : 0L;
        boolean isCurrentUser = row.getUserId() != null && row.getUserId() == actorId;
        boolean canForceLogout = !isCurrentUser && !isSuperAdmin;
        return new OnlineUserVo(
                Long.toString(row.getRecordId()),
                Long.toString(row.getUserId()),
                row.getUsername(),
                row.getNickname(),
                Long.toString(row.getUserVersion()),
                isSuperAdmin,
                isCurrentUser,
                canForceLogout,
                List.copyOf(userDepartments),
                row.getSourceIp(),
                row.getRegionType(),
                row.getRegion(),
                row.getBrowser(),
                row.getOs(),
                loginAt,
                lastActivityAt,
                duration);
    }

    private static String cleanText(String raw, int maxCodePoints, String field) {
        if (raw == null) return null;
        String trimmed = raw.strip();
        if (trimmed.isEmpty()) return null;
        if (trimmed.codePointCount(0, trimmed.length()) > maxCodePoints) {
            throw invalid(field);
        }
        return trimmed;
    }

    private static String normalizeRegionType(String raw) {
        if (raw == null) return null;
        String normalized = raw.strip().toUpperCase(Locale.ROOT);
        if (normalized.isEmpty()) return null;
        if (!REGION_TYPES.contains(normalized)) {
            throw invalid("regionType");
        }
        return normalized;
    }

    private static BusinessException invalid(String field) {
        return BusinessException.error(
                ErrorCode.VALIDATION_ERROR,
                new ValidationDetails(List.of(ValidationDetails.FieldError.invalid(field))));
    }
}
