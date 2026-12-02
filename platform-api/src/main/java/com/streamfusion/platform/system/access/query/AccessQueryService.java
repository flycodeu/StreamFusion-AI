package com.streamfusion.platform.system.access.query;

import static com.streamfusion.platform.system.access.query.AccessQueryRules.*;

import com.streamfusion.platform.common.exception.BusinessException;
import com.streamfusion.platform.common.exception.ErrorCode;
import com.streamfusion.platform.common.validation.DecimalInput;
import com.streamfusion.platform.system.access.query.mapper.AccessQueryMapper;
import com.streamfusion.platform.system.access.service.AccessService;
import com.streamfusion.platform.system.auth.security.ModuleAuthorizationService;
import com.streamfusion.platform.system.auth.service.CurrentUserService;
import java.time.Clock;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

/** Read-only query and workbook export service for role, user, and menu access diagnostics. */
@Service
@RequiredArgsConstructor
@Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
public class AccessQueryService {
    private final AccessQueryMapper queries;
    private final AccessPageCatalog pageCatalog;
    private final AccessService access;
    private final CurrentUserService current;
    private final ModuleAuthorizationService authorization;
    private final AccessQueryIdentities userIdentities;
    private final Clock clock;

    public record ExportFile(String filename, byte[] bytes) {}

    public ExportFile exportPages(String keyword) {
        AccessQueryDto input = new AccessQueryDto();
        input.setKeyword(keyword);
        return AccessQueryExportService.exportPages(
                validate(input), pageCatalog, queries, userIdentities, clock);
    }

    public AccessQueryViews.Result<AccessQueryViews.UserIdentity> users(AccessQueryDto input) {
        Query query = validate(input);
        return result(
                clock,
                userIdentities.list(queries.users(query.keyword(), query.offset(), query.size())),
                query,
                queries.userCount(query.keyword()),
                null,
                null);
    }

    public AccessQueryViews.Result<AccessQueryViews.PageInfo> pages(AccessQueryDto input) {
        Query query = validate(input);
        List<AccessQueryViews.PageInfo> matches =
                matchingPages(pageCatalog.byId().values(), query.term());
        return result(clock, slice(matches, query), query, matches.size(), null, null);
    }

    public AccessQueryViews.Result<AccessQueryViews.RoleOverview> roles(AccessQueryDto input) {
        Query query = validate(input);
        Map<Long, AccessQueryViews.PageInfo> pages = pageCatalog.byId();
        var roleRows = queries.roles(query.keyword(), query.offset(), query.size());
        List<Long> enabledRoleIds =
                roleRows.stream()
                        .filter(AccessQueryRules::roleEnabled)
                        .map(AccessQueryRows.RoleRow::getId)
                        .toList();
        Map<Long, Long> effectiveByRole = new HashMap<>();
        if (!enabledRoleIds.isEmpty()) {
            for (var assignment : queries.rolePageAssignments(enabledRoleIds)) {
                if (pageEffective(pages.get(assignment.getMenuId()))) {
                    effectiveByRole.merge(assignment.getRoleId(), 1L, Long::sum);
                }
            }
        }
        var rows =
                roleRows.stream()
                        .map(
                                row ->
                                        new AccessQueryViews.RoleOverview(
                                                role(row),
                                                row.getUserCount(),
                                                row.getUsableUserCount(),
                                                row.getPageCount(),
                                                effectiveByRole.getOrDefault(row.getId(), 0L)))
                        .toList();
        return result(clock, rows, query, queries.roleCount(query.keyword()), null, null);
    }

    public AccessQueryViews.Result<AccessQueryViews.RolePage> rolePages(
            String roleId, AccessQueryDto input) {
        Query query = validate(input);
        long id = DecimalInput.id(roleId, "roleId");
        AccessQueryRows.RoleRow role = requireRole(id);
        Map<Long, AccessQueryViews.PageInfo> pages = pageCatalog.byId();
        List<Long> assigned = queries.rolePageIds(id);
        if (assigned.size() > 1000) throw BusinessException.error(ErrorCode.CONFLICT);
        var matches =
                matchingPages(
                        assigned.stream().map(pages::get).filter(Objects::nonNull).toList(),
                        query.term());
        var rows =
                slice(matches, query).stream()
                        .map(
                                page ->
                                        new AccessQueryViews.RolePage(
                                                page,
                                                pageEffective(page) && roleEnabled(role),
                                                roleBlockers(page, role)))
                        .toList();
        return result(clock, rows, query, matches.size(), null, null);
    }

    public AccessQueryViews.Result<AccessQueryViews.UserIdentity> roleUsers(
            String roleId, AccessQueryDto input) {
        Query query = validate(input);
        long id = DecimalInput.id(roleId, "roleId");
        requireRole(id);
        var rows =
                userIdentities.list(
                        queries.roleUsers(id, query.keyword(), query.offset(), query.size()));
        return result(clock, rows, query, queries.roleUserCount(id, query.keyword()), null, null);
    }

    public AccessQueryViews.Result<AccessQueryViews.PageOverview> pageOverview(
            AccessQueryDto input) {
        Query query = validate(input);
        var matches = matchingPages(pageCatalog.byId().values(), query.term());
        var selected = slice(matches, query);
        Map<Long, AccessQueryRows.PageCountsRow> counts =
                selected.isEmpty()
                        ? Map.of()
                        : queries
                                .pageCounts(
                                        selected.stream()
                                                .map(page -> Long.parseLong(page.id()))
                                                .toList())
                                .stream()
                                .collect(
                                        Collectors.toMap(
                                                AccessQueryRows.PageCountsRow::getMenuId,
                                                Function.identity()));
        var rows =
                selected.stream()
                        .map(
                                page -> {
                                    var count = counts.get(Long.parseLong(page.id()));
                                    boolean effective = pageEffective(page);
                                    return new AccessQueryViews.PageOverview(
                                            page,
                                            count == null ? 0 : count.getRoleCount(),
                                            count == null || !effective
                                                    ? 0
                                                    : count.getActiveRoleCount(),
                                            count == null ? 0 : count.getUserCount(),
                                            count == null || !effective
                                                    ? 0
                                                    : count.getEligibleUserCount());
                                })
                        .toList();
        return result(clock, rows, query, matches.size(), null, null);
    }

    public AccessQueryViews.Result<AccessQueryViews.UserPage> userPages(
            String userId, AccessQueryDto input) {
        Query query = validate(input);
        long uid = DecimalInput.id(userId, "userId");
        AccessQueryViews.UserIdentity subject = requireUser(uid);
        Map<Long, AccessQueryViews.PageInfo> pages = pageCatalog.byId();
        List<AccessQueryRows.GrantRow> grants = queries.userGrants(uid);
        if (grants.size() > 1000) throw BusinessException.error(ErrorCode.CONFLICT);
        List<AccessQueryRows.GrantRow> matches =
                grants.stream()
                        .filter(
                                grant -> {
                                    var page = pages.get(grant.getMenuId());
                                    return page != null
                                            && (input.getModuleKey() == null
                                                    || input.getModuleKey()
                                                            .equals(page.moduleKey()))
                                            && pageMatches(page, query.term())
                                            && (input.isIncludeInactive()
                                                    || (subject.accountUsable()
                                                            && effective(
                                                                    page,
                                                                    grant.getActiveSourceCount())));
                                })
                        .sorted(
                                Comparator.comparing(
                                        grant -> pages.get(grant.getMenuId()).menuPath()))
                        .toList();
        List<AccessQueryRows.GrantRow> selected = slice(matches, query);
        Map<Long, List<AccessQueryViews.RoleIdentity>> sources =
                selected.isEmpty()
                        ? Map.of()
                        : sources(
                                queries.userPageSources(
                                        uid,
                                        selected.stream()
                                                .map(AccessQueryRows.GrantRow::getMenuId)
                                                .toList()));
        Set<String> grantedModules = new HashSet<>(access.snapshot(uid).getModules());
        List<AccessQueryViews.UserPage> rows =
                selected.stream()
                        .map(
                                grant -> {
                                    var page = pages.get(grant.getMenuId());
                                    boolean effective =
                                            effective(page, grant.getActiveSourceCount());
                                    return new AccessQueryViews.UserPage(
                                            page,
                                            effective,
                                            subject.accountUsable(),
                                            effective && subject.accountUsable(),
                                            grantedModules.contains(page.moduleKey()),
                                            grant.getSourceCount(),
                                            sources.getOrDefault(grant.getMenuId(), List.of()),
                                            blockers(
                                                    page,
                                                    subject,
                                                    grant.getSourceCount(),
                                                    grant.getActiveSourceCount()));
                                })
                        .toList();
        return result(clock, rows, query, matches.size(), subject, null);
    }

    public AccessQueryViews.Result<AccessQueryViews.PageUser> pageUsers(
            String pageId, AccessQueryDto input) {
        Query query = validate(input);
        long mid = DecimalInput.id(pageId, "pageId");
        var page = pageCatalog.require(mid);
        Long uid = input.getUserId() == null ? null : DecimalInput.id(input.getUserId(), "userId");
        var subject = uid == null ? null : requireUser(uid);
        if (!input.isIncludeInactive() && !pageEffective(page))
            return result(clock, List.of(), query, 0, subject, page);
        List<AccessQueryRows.UserRow> selected =
                queries.pageUsers(
                        mid,
                        uid,
                        query.keyword(),
                        input.isIncludeInactive(),
                        query.offset(),
                        query.size());
        Map<Long, AccessQueryViews.UserIdentity> identities = userIdentities.byId(selected);
        Map<Long, List<AccessQueryViews.RoleIdentity>> sources =
                selected.isEmpty()
                        ? Map.of()
                        : sources(
                                queries.pageUserSources(
                                        mid,
                                        selected.stream()
                                                .map(AccessQueryRows.UserRow::getId)
                                                .toList()));
        Set<Long> moduleUsers =
                selected.isEmpty() || !page.moduleRegistered()
                        ? Set.of()
                        : Set.copyOf(
                                queries.moduleUsers(
                                        page.moduleKey(),
                                        selected.stream()
                                                .map(AccessQueryRows.UserRow::getId)
                                                .toList()));
        var rows =
                selected.stream()
                        .map(
                                row -> {
                                    var identity = identities.get(row.getId());
                                    boolean effective = effective(page, row.getActiveSourceCount());
                                    return new AccessQueryViews.PageUser(
                                            identity,
                                            effective,
                                            effective && identity.accountUsable(),
                                            moduleUsers.contains(row.getId()),
                                            row.getSourceCount(),
                                            sources.getOrDefault(row.getId(), List.of()),
                                            blockers(
                                                    page,
                                                    identity,
                                                    row.getSourceCount(),
                                                    row.getActiveSourceCount()));
                                })
                        .toList();
        return result(
                clock,
                rows,
                query,
                queries.pageUserCount(mid, uid, query.keyword(), input.isIncludeInactive()),
                subject,
                page);
    }

    public AccessQueryViews.Result<AccessQueryViews.PageRole> pageRoles(
            String pageId, AccessQueryDto input) {
        Query query = validate(input);
        long mid = DecimalInput.id(pageId, "pageId");
        var page = pageCatalog.require(mid);
        Long uid = input.getUserId() == null ? null : DecimalInput.id(input.getUserId(), "userId");
        var subject = uid == null ? null : requireUser(uid);
        var inspection = uid == null ? null : inspect(mid, uid, page, subject);
        if (!input.isIncludeInactive() && !pageEffective(page))
            return result(clock, List.of(), query, 0, subject, page, inspection);
        var rows =
                queries
                        .pageRoles(
                                mid,
                                uid,
                                query.keyword(),
                                input.isIncludeInactive(),
                                query.offset(),
                                query.size())
                        .stream()
                        .map(
                                row ->
                                        new AccessQueryViews.PageRole(
                                                role(row),
                                                pageEffective(page) && roleEnabled(row),
                                                row.getUserCount(),
                                                roleBlockers(page, row)))
                        .toList();
        return result(
                clock,
                rows,
                query,
                queries.pageRoleCount(mid, uid, query.keyword(), input.isIncludeInactive()),
                subject,
                page,
                inspection);
    }

    /**
     * One explicitly selected user's explanation shares the role-list transaction and timestamp.
     */
    private AccessQueryViews.PageUser inspect(
            long menuId,
            long userId,
            AccessQueryViews.PageInfo page,
            AccessQueryViews.UserIdentity subject) {
        var row = queries.pageUsers(menuId, userId, null, true, 0, 1).getFirst();
        boolean effective = effective(page, row.getActiveSourceCount());
        boolean moduleAccess =
                page.moduleRegistered()
                        && !queries.moduleUsers(page.moduleKey(), List.of(userId)).isEmpty();
        return new AccessQueryViews.PageUser(
                subject,
                effective,
                effective && subject.accountUsable(),
                moduleAccess,
                row.getSourceCount(),
                List.of(),
                blockers(page, subject, row.getSourceCount(), row.getActiveSourceCount()));
    }

    private Query validate(AccessQueryDto input) {
        long actor = current.requireNormal().getId();
        authorization.recheckCurrentRequest(actor);
        return normalize(input);
    }

    private AccessQueryViews.UserIdentity requireUser(long id) {
        var row = queries.user(id);
        if (row == null) throw BusinessException.error(ErrorCode.NOT_FOUND);
        return userIdentities.list(List.of(row)).getFirst();
    }

    private AccessQueryRows.RoleRow requireRole(long id) {
        var role = queries.role(id);
        if (role == null) throw BusinessException.error(ErrorCode.NOT_FOUND);
        return role;
    }
}
