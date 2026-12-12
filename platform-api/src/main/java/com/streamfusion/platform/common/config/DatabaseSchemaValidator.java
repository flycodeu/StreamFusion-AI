package com.streamfusion.platform.common.config;

import com.baomidou.mybatisplus.core.metadata.TableInfo;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import javax.sql.DataSource;
import org.apache.ibatis.session.SqlSessionFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.context.annotation.Profile;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;

/** Read-only startup check; schema installation and upgrades remain explicit operations. */
@Component
@Profile("!it")
@Order(Ordered.HIGHEST_PRECEDENCE)
public class DatabaseSchemaValidator implements ApplicationRunner {
    private final DataSource source;
    private final Map<String, Set<String>> required = new TreeMap<>();

    public DatabaseSchemaValidator(DataSource source, SqlSessionFactory sessions) {
        this.source = source;
        // Use this factory's mapped entities, not a second list of entity column definitions.
        var configuration = sessions.getConfiguration();
        configuration.getMappedStatementNames().stream()
                .filter(name -> name.contains("."))
                .map(configuration::getMappedStatement)
                .flatMap(statement -> statement.getResultMaps().stream())
                .forEach(
                        result -> {
                            TableInfo table = TableInfoHelper.getTableInfo(result.getType());
                            if (table == null
                                    || !table.getEntityType()
                                            .getPackageName()
                                            .startsWith("com.streamfusion.platform.")) return;
                            Set<String> columns =
                                    required.computeIfAbsent(
                                            table.getTableName(), key -> new LinkedHashSet<>());
                            if (table.havePK()) columns.add(table.getKeyColumn());
                            table.getFieldList().forEach(field -> columns.add(field.getColumn()));
                        });
        if (required.isEmpty()) {
            throw new IllegalStateException("数据库结构检查未能读取实体映射，请检查 MyBatis 配置。");
        }
        required.put("sys_watermark_policy", Set.of("id", "visible", "full_ip", "version"));
        // The catalog uses JDBC projections rather than mapped entities.
        required.put("algo_scenario_category", Set.of("id", "code", "name", "version"));
        required.put(
                "algo_task",
                Set.of(
                        "id",
                        "camera_id",
                        "draft_json",
                        "version",
                        "published_version",
                        "active_assignment_id",
                        "desired_state",
                        "actual_state"));
        required.put(
                "algo_task_version",
                Set.of(
                        "task_id",
                        "task_version",
                        "camera_id",
                        "stream_profile_id",
                        "config_json",
                        "target_node_id"));
        required.put(
                "algo_task_assignment",
                Set.of(
                        "id",
                        "epoch",
                        "task_version",
                        "spec_text",
                        "instance_id",
                        "node_name_snapshot",
                        "reason_code",
                        "spec_sha256",
                        "source_fingerprint",
                        "source_health_sequence",
                        "source_health_json",
                        "state",
                        "run_id",
                        "lease_until",
                        "video_revoked_at",
                        "accepted_at"));
        required.put(
                "algo_task_scenario_ref",
                Set.of("task_id", "task_version", "binding_id", "scenario_id"));
        required.put(
                "algo_task_operation",
                Set.of("actor_id", "operation_id", "request_sha256", "response_json"));
        required.put(
                "algo_node",
                Set.of(
                        "node_id",
                        "instance_id",
                        "name",
                        "scenario_codes",
                        "assignment_revision",
                        "last_heartbeat_at"));
        required.put(
                "algo_node_profile",
                Set.of(
                        "node_id",
                        "display_name",
                        "management_protocol",
                        "management_host",
                        "management_port",
                        "access_token_hash",
                        "access_token_hint",
                        "token_updated_at",
                        "last_probe_at",
                        "last_probe_ok",
                        "last_probe_message",
                        "max_tasks",
                        "schedulable",
                        "allow_credentialed_stream",
                        "remark",
                        "version",
                        "created_at",
                        "updated_at"));
        required.put(
                "algo_node_capability",
                Set.of(
                        "node_id",
                        "instance_id",
                        "sample_sequence",
                        "report_json",
                        "received_at",
                        "last_attempt_ok"));
        required.put(
                "algo_task_result",
                Set.of(
                        "event_id",
                        "assignment_id",
                        "task_version",
                        "binding_id",
                        "observed_at",
                        "evidence_ref",
                        "group_id",
                        "root_group_id",
                        "group_path_json",
                        "task_id",
                        "camera_id",
                        "run_id",
                        "assignment_epoch",
                        "source_node_id",
                        "source_node_name",
                        "source_instance_id",
                        "reason_code",
                        "subject_key",
                        "confidence",
                        "model_code",
                        "model_sha256",
                        "source_width",
                        "source_height",
                        "total_box_count",
                        "received_at",
                        "time_source",
                        "last_revision",
                        "annotated_state",
                        "image_error_code",
                        "result_kind",
                        "output_json",
                        "video_json",
                        "boxes_json",
                        "storage_instance_id",
                        "bucket",
                        "object_key",
                        "image_size_bytes",
                        "image_sha256"));
        required.put(
                "algo_task_result_receipt",
                Set.of("event_id", "revision", "operation", "payload_sha256", "accepted_at"));
        required.put(
                "algo_scenario",
                Set.of(
                        "id",
                        "scenario_code",
                        "defaults_json",
                        "catalog_slot",
                        "name",
                        "category",
                        "enabled",
                        "version",
                        "created_by",
                        "updated_by",
                        "created_at",
                        "updated_at"));
        // Relationship tables use explicit XML writes and have no MyBatis-Plus entity.
        required.put("sys_user_role", Set.of("user_id", "role_id", "created_at", "created_by"));
        required.put("sys_user_dept", Set.of("user_id", "dept_id", "created_at", "created_by"));
        required.put("sys_role_menu", Set.of("role_id", "menu_id", "created_at", "created_by"));
        required.put(
                "camera_user_group_grant",
                Set.of("user_id", "group_id", "created_at", "created_by"));
        required.put(
                "camera_user_device_grant",
                Set.of("user_id", "device_id", "created_at", "created_by"));
        required.put(
                "camera_device_source", Set.of("source_id", "external_device_key", "device_id"));
        required.put(
                "camera_channel_source", Set.of("source_id", "external_channel_key", "channel_id"));
        required.put(
                "camera_group_history",
                Set.of("id", "subject_kind", "subject_id", "target_id", "effective_at"));
        required.put("camera_device_group", Set.of("device_id", "group_id"));
        // Layer snapshots have a composite key and use explicit mapper statements.
        required.put(
                "camera_status_snapshot",
                Set.of(
                        "profile_id",
                        "camera_id",
                        "layer",
                        "probe_kind",
                        "observation_value",
                        "reason_code",
                        "observed_at",
                        "state_since",
                        "last_accessible_at",
                        "last_failed_at",
                        "read_at",
                        "media_window_started_at",
                        "media_window_ended_at",
                        "media_first_frames",
                        "media_last_frames",
                        "media_sample_count",
                        "media_max_gap_ms",
                        "check_requested_at",
                        "check_id",
                        "connection_key_id",
                        "connection_digest",
                        "updated_at"));
    }

    @Override
    public void run(ApplicationArguments arguments) {
        validate();
    }

    public void validate() {
        List<String> missing = new ArrayList<>();
        try (Connection connection = source.getConnection()) {
            Map<String, String> tables = new TreeMap<>();
            try (var rows =
                    connection
                            .getMetaData()
                            .getTables(
                                    connection.getCatalog(),
                                    connection.getSchema(),
                                    "%",
                                    new String[] {"TABLE", "BASE TABLE"})) {
                while (rows.next()) {
                    String tableName = rows.getString("TABLE_NAME");
                    tables.put(tableName.toLowerCase(Locale.ROOT), tableName);
                }
            }
            for (var entry : required.entrySet()) {
                String table = entry.getKey();
                if (!tables.containsKey(table)) {
                    missing.add(table);
                    continue;
                }
                // Identifiers come exclusively from mapped code, never a request or configuration.
                try (var statement = connection.createStatement()) {
                    statement.setQueryTimeout(5);
                    try (var rows =
                            statement.executeQuery("SELECT * FROM " + table + " WHERE 1=0")) {
                        Set<String> columns = new LinkedHashSet<>();
                        var metadata = rows.getMetaData();
                        for (int index = 1; index <= metadata.getColumnCount(); index++) {
                            columns.add(metadata.getColumnName(index).toLowerCase(Locale.ROOT));
                        }
                        entry.getValue().stream()
                                .filter(column -> !columns.contains(column))
                                .sorted()
                                .forEach(column -> missing.add(table + "." + column));
                    }
                }
                if ("algo_scenario".equals(table)
                        && !hasScenarioCategoryKey(connection, tables.get(table))) {
                    missing.add("algo_scenario.category -> algo_scenario_category.code");
                }
                if ("camera_device_group".equals(table)
                        && !hasUniqueKey(connection, tables.get(table), List.of("device_id"))) {
                    missing.add("camera_device_group.UNIQUE(device_id)");
                }
                if ("algo_scenario".equals(table)
                        && !hasUniqueKey(
                                connection,
                                tables.get(table),
                                List.of("scenario_code", "catalog_slot"))) {
                    missing.add("algo_scenario.UNIQUE(scenario_code,catalog_slot)");
                }
                if ("camera_status_snapshot".equals(table)) {
                    var keyColumns = new TreeMap<Short, String>();
                    try (var keys =
                            connection
                                    .getMetaData()
                                    .getPrimaryKeys(
                                            connection.getCatalog(),
                                            connection.getSchema(),
                                            tables.get(table))) {
                        while (keys.next())
                            keyColumns.put(
                                    keys.getShort("KEY_SEQ"),
                                    keys.getString("COLUMN_NAME").toLowerCase(Locale.ROOT));
                    }
                    if (!List.of("profile_id", "layer")
                            .equals(new ArrayList<>(keyColumns.values())))
                        missing.add("camera_status_snapshot.PRIMARY KEY(profile_id,layer)");
                }
            }
        } catch (SQLException exception) {
            throw new IllegalStateException(
                    "数据库结构检查失败，请核对数据库连接及读取权限（SQLState="
                            + exception.getSQLState()
                            + "）。参见 platform-api/sql/README.md。");
        }
        if (!missing.isEmpty()) {
            throw new IllegalStateException(
                    "数据库结构不完整，缺少："
                            + String.join("、", missing)
                            + "。请按 platform-api/sql/README.md 初始化空库或备份后增量升级已有库；"
                            + "禁止在已有数据的库重放初始化脚本。");
        }
    }

    private static boolean hasUniqueKey(Connection connection, String table, List<String> columns)
            throws SQLException {
        var indexes = new TreeMap<String, TreeMap<Short, String>>();
        try (var rows =
                connection
                        .getMetaData()
                        .getIndexInfo(
                                connection.getCatalog(),
                                connection.getSchema(),
                                table,
                                true,
                                false)) {
            while (rows.next()) {
                String name = rows.getString("INDEX_NAME");
                String column = rows.getString("COLUMN_NAME");
                if (name != null && column != null)
                    indexes.computeIfAbsent(name, ignored -> new TreeMap<>())
                            .put(
                                    rows.getShort("ORDINAL_POSITION"),
                                    column.toLowerCase(Locale.ROOT));
            }
        }
        return indexes.values().stream()
                .anyMatch(index -> columns.equals(new ArrayList<>(index.values())));
    }

    private static boolean hasScenarioCategoryKey(Connection connection, String table)
            throws SQLException {
        try (var keys =
                connection
                        .getMetaData()
                        .getImportedKeys(connection.getCatalog(), connection.getSchema(), table)) {
            while (keys.next()) {
                if ("category".equalsIgnoreCase(keys.getString("FKCOLUMN_NAME"))
                        && "algo_scenario_category".equalsIgnoreCase(keys.getString("PKTABLE_NAME"))
                        && "code".equalsIgnoreCase(keys.getString("PKCOLUMN_NAME"))) return true;
            }
        }
        return false;
    }
}
