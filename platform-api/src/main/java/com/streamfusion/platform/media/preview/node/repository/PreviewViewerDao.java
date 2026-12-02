package com.streamfusion.platform.media.preview.node.repository;

import com.streamfusion.platform.media.preview.PreviewFailure;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.List;
import org.springframework.jdbc.core.JdbcTemplate;

/** Persistence access for {@code preview_viewer} lease and source bindings. */
final class PreviewViewerDao {
    private final JdbcTemplate sql;

    PreviewViewerDao(JdbcTemplate sql) {
        this.sql = sql;
    }

    List<PreviewNodeRepository.Viewer> viewers() {
        return sql.query(
                "SELECT * FROM preview_viewer ORDER BY viewer_id LIMIT 1089",
                (row, i) -> viewer(row));
    }

    PreviewNodeRepository.Viewer viewer(String id) {
        return sql
                .query(
                        "SELECT * FROM preview_viewer WHERE viewer_id=?",
                        (row, i) -> viewer(row),
                        id)
                .stream()
                .findFirst()
                .orElse(null);
    }

    List<PreviewNodeRepository.Viewer> viewers(String nodeId) {
        return viewers().stream().filter(v -> v.nodeId().equals(nodeId)).toList();
    }

    void prepare(PreviewNodeRepository.Viewer viewer) {
        sql.update(
                "INSERT INTO preview_viewer(viewer_id,node_id,boot_id,config_version,state) VALUES(?,?,?,?,?)",
                viewer.id(),
                viewer.nodeId(),
                viewer.bootId(),
                viewer.configVersion(),
                viewer.state());
    }

    boolean canReuseSource(String id) {
        return sql.queryForObject(
                        "SELECT COUNT(*) FROM preview_viewer a JOIN preview_viewer b ON a.profile_id=b.profile_id AND a.connection_key=b.connection_key AND a.node_id=b.node_id WHERE a.viewer_id=? AND b.viewer_id<>a.viewer_id AND b.state='READY'",
                        Integer.class,
                        id)
                > 0;
    }

    boolean transcodeAllowed(String id) {
        return sql.queryForObject(
                        "SELECT COUNT(*) FROM preview_viewer v JOIN preview_output o ON v.profile_id=o.profile_id AND v.output_key=o.output_key WHERE viewer_id=? AND o.transcode_units>0",
                        Integer.class,
                        id)
                > 0;
    }

    boolean scheduled(String id) {
        return sql.queryForObject(
                        "SELECT COUNT(*) FROM preview_viewer WHERE viewer_id=? AND output_key IS NOT NULL",
                        Integer.class,
                        id)
                > 0;
    }

    void source(String id, long profile, String connectionKey) {
        if (sql.queryForObject(
                        "SELECT COUNT(*) FROM preview_viewer WHERE profile_id=? AND connection_key<>?",
                        Integer.class,
                        profile,
                        connectionKey)
                > 0) throw new PreviewFailure("SOURCE_GENERATION_PENDING");
        sql.update(
                "UPDATE preview_viewer SET profile_id=?,connection_key=? WHERE viewer_id=?",
                profile,
                connectionKey,
                id);
    }

    void state(String id, String state) {
        sql.update("UPDATE preview_viewer SET state=? WHERE viewer_id=?", state, id);
    }

    void closed(String id) {
        sql.update("DELETE FROM preview_viewer WHERE viewer_id=?", id);
    }

    private PreviewNodeRepository.Viewer viewer(ResultSet row) throws SQLException {
        return new PreviewNodeRepository.Viewer(
                row.getString("viewer_id"),
                row.getString("node_id"),
                row.getString("boot_id"),
                row.getString("config_version"),
                row.getString("state"));
    }
}
