package com.streamfusion.platform.system.access.query;

import com.streamfusion.platform.common.exception.BusinessException;
import com.streamfusion.platform.common.exception.ErrorCode;
import com.streamfusion.platform.common.util.SqlPatterns;
import java.time.Clock;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.stream.Collectors;

/** Query normalization, filtering, blocker computation, and page slicing for access queries. */
final class AccessQueryRules {
    record Query(int page, int size, long offset, String term, String keyword) {}

    private static final Comparator<AccessQueryViews.PageInfo> PAGE_ORDER =
            Comparator.comparing(AccessQueryViews.PageInfo::menuPath)
                    .thenComparing(AccessQueryViews.PageInfo::id);

    private AccessQueryRules() {}

    static Query normalize(AccessQueryDto input) {
        input.toPage();
        String term = input.getKeyword() == null ? "" : input.getKeyword().strip();
        if (term.codePointCount(0, term.length()) > 64
                || (input.getModuleKey() != null
                        && !input.getModuleKey().matches("[A-Za-z][A-Za-z0-9_:-]{0,63}"))) {
            throw BusinessException.error(ErrorCode.VALIDATION_ERROR);
        }
        String keyword = term.isEmpty() ? null : SqlPatterns.escapeLike(term);
        return new Query(
                input.getPage(),
                input.getSize(),
                (long) (input.getPage() - 1) * input.getSize(),
                term,
                keyword);
    }

    static List<AccessQueryViews.PageInfo> matchingPages(
            Collection<AccessQueryViews.PageInfo> pages, String term) {
        return pages.stream().filter(page -> pageMatches(page, term)).sorted(PAGE_ORDER).toList();
    }

    static boolean pageMatches(AccessQueryViews.PageInfo page, String term) {
        return matches(page.menuPath(), term) || matches(page.path(), term);
    }

    static boolean roleEnabled(AccessQueryRows.RoleRow role) {
        return "ENABLED".equals(role.getStatus());
    }

    static List<AccessQueryViews.Blocker> roleBlockers(
            AccessQueryViews.PageInfo page, AccessQueryRows.RoleRow role) {
        if (roleEnabled(role)) return page.blockers();
        var blockers = new ArrayList<>(page.blockers());
        blockers.add(
                new AccessQueryViews.Blocker(
                        "ROLE_DISABLED", role.getId().toString(), role.getName()));
        return List.copyOf(blockers);
    }

    static AccessQueryViews.RoleIdentity role(AccessQueryRows.RoleRow row) {
        return new AccessQueryViews.RoleIdentity(
                row.getId().toString(), row.getCode(), row.getName(), row.getStatus());
    }

    static Map<Long, List<AccessQueryViews.RoleIdentity>> sources(
            List<AccessQueryRows.SourceRow> rows) {
        return rows.stream()
                .collect(
                        Collectors.groupingBy(
                                AccessQueryRows.SourceRow::getSubjectId,
                                Collectors.mapping(AccessQueryRules::role, Collectors.toList())));
    }

    static boolean pageEffective(AccessQueryViews.PageInfo page) {
        return page != null && page.chainEnabled() && page.moduleRegistered();
    }

    static boolean effective(AccessQueryViews.PageInfo page, long activeSources) {
        return activeSources > 0 && pageEffective(page);
    }

    static List<AccessQueryViews.Blocker> blockers(
            AccessQueryViews.PageInfo page,
            AccessQueryViews.UserIdentity user,
            long sourceCount,
            long activeSourceCount) {
        List<AccessQueryViews.Blocker> result = new ArrayList<>(page.blockers());
        if (sourceCount == 0)
            result.add(new AccessQueryViews.Blocker("NO_PAGE_GRANT", page.id(), page.name()));
        else if (activeSourceCount == 0)
            result.add(new AccessQueryViews.Blocker("NO_ACTIVE_ROLE", user.id(), user.username()));
        if (user.status() == 2)
            result.add(new AccessQueryViews.Blocker("USER_DISABLED", user.id(), user.username()));
        if (user.mustChangePassword())
            result.add(
                    new AccessQueryViews.Blocker(
                            "PASSWORD_CHANGE_REQUIRED", user.id(), user.username()));
        return List.copyOf(result);
    }

    static <T> List<T> slice(List<T> rows, Query query) {
        int start = (int) Math.min(rows.size(), query.offset());
        return rows.subList(start, Math.min(rows.size(), start + query.size()));
    }

    static <T> AccessQueryViews.Result<T> result(
            Clock clock,
            List<T> rows,
            Query query,
            long total,
            AccessQueryViews.UserIdentity user,
            AccessQueryViews.PageInfo page) {
        return result(clock, rows, query, total, user, page, null);
    }

    static <T> AccessQueryViews.Result<T> result(
            Clock clock,
            List<T> rows,
            Query query,
            long total,
            AccessQueryViews.UserIdentity user,
            AccessQueryViews.PageInfo page,
            AccessQueryViews.PageUser inspection) {
        return new AccessQueryViews.Result<>(
                List.copyOf(rows),
                query.page(),
                query.size(),
                total,
                clock.instant(),
                user,
                page,
                inspection);
    }

    private static boolean matches(String value, String keyword) {
        return value != null
                && value.toLowerCase(Locale.ROOT).contains(keyword.toLowerCase(Locale.ROOT));
    }
}
