package com.streamfusion.platform.monitor.audit.maintenance.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.streamfusion.platform.audit.pojo.vo.AuditEntryVo;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.io.Writer;
import java.util.Arrays;
import java.util.Map;

/** Serialization and HTTP download header helpers for audit log exports. */
final class AuditExportFormatter {
    private static final String CSV_HEADER =
            "\ufeff记录ID,操作时间,操作人,账号ID,目标类型编码,对象名称,对象ID,动作编码,结果,原因码,请求标识,变更摘要\r\n";

    private AuditExportFormatter() {}

    static void writeHeader(Writer output, String format) throws IOException {
        if ("CSV".equals(format)) output.write(CSV_HEADER);
    }

    static void writeRow(
            Writer output,
            String format,
            ObjectMapper json,
            AuditEntryVo entry,
            Map<String, ?> selected)
            throws IOException {
        if ("JSONL".equals(format)) {
            output.write(
                    json.writeValueAsString(
                                    Map.of(
                                            "schemaVersion",
                                            1,
                                            "record",
                                            entry,
                                            "changes",
                                            selected))
                            + "\n");
            return;
        }
        String actor = entry.actor() == null ? entry.username() : entry.actor().name();
        String target = entry.target() == null ? null : entry.target().name();
        output.write(
                String.join(
                                ",",
                                Arrays.asList(
                                                entry.id(),
                                                entry.createdAt().toString(),
                                                actor,
                                                entry.actorId(),
                                                entry.module(),
                                                target,
                                                entry.targetId(),
                                                entry.action(),
                                                entry.result(),
                                                entry.reasonCode(),
                                                entry.traceId(),
                                                json.writeValueAsString(selected))
                                        .stream()
                                        .map(AuditExportStorage::csv)
                                        .toList())
                        + "\r\n");
    }

    static void applyDownloadHeaders(
            HttpServletResponse response, long exportId, String format, long fileBytes) {
        response.setContentType(
                "CSV".equals(format)
                        ? "text/csv;charset=UTF-8"
                        : "application/x-ndjson;charset=UTF-8");
        response.setHeader(
                "Content-Disposition",
                "attachment; filename=\"audit-"
                        + exportId
                        + ("CSV".equals(format) ? ".csv" : ".jsonl")
                        + "\"");
        response.setHeader("Cache-Control", "no-store");
        response.setHeader("X-Content-Type-Options", "nosniff");
        response.setContentLengthLong(fileBytes);
    }
}
