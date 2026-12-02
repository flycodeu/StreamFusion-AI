package com.streamfusion.platform.system.access.query;

import com.streamfusion.platform.common.util.PlatformTime;
import com.streamfusion.platform.system.access.query.mapper.AccessQueryMapper;
import java.time.Clock;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** Workbook export assembly for access query page assignments. */
final class AccessQueryExportService {
    private static final DateTimeFormatter EXPORT_TIME =
            DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss").withZone(PlatformTime.ZONE);

    private AccessQueryExportService() {}

    static AccessQueryService.ExportFile exportPages(
            AccessQueryRules.Query query,
            AccessPageCatalog pageCatalog,
            AccessQueryMapper queries,
            AccessQueryIdentities userIdentities,
            Clock clock) {
        List<AccessQueryViews.PageInfo> selected =
                AccessQueryRules.matchingPages(pageCatalog.byId().values(), query.term());
        List<AccessQueryViews.PageInfo> effectivePages =
                selected.stream().filter(AccessQueryRules::pageEffective).toList();
        List<AccessQueryRows.ExportAssignmentRow> assignments =
                effectivePages.isEmpty()
                        ? List.of()
                        : queries.exportAssignments(
                                effectivePages.stream()
                                        .map(page -> Long.parseLong(page.id()))
                                        .toList());
        AccessQueryWorkbook.requireAssignmentLimit(assignments.size());
        Map<Long, AccessQueryViews.UserIdentity> people = userIdentities.byId(assignments);
        Map<Long, List<AccessQueryViews.UserIdentity>> byPage = new HashMap<>();
        for (var assignment : assignments) {
            byPage.computeIfAbsent(assignment.getMenuId(), ignored -> new ArrayList<>())
                    .add(people.get(assignment.getId()));
        }
        List<AccessQueryWorkbook.PageRow> rows =
                selected.stream()
                        .map(
                                page ->
                                        new AccessQueryWorkbook.PageRow(
                                                page,
                                                byPage.getOrDefault(
                                                        Long.parseLong(page.id()), List.of())))
                        .toList();
        String filename = "access-pages-" + EXPORT_TIME.format(clock.instant()) + ".xlsx";
        return new AccessQueryService.ExportFile(filename, AccessQueryWorkbook.write(rows));
    }
}
