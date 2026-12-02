package com.streamfusion.platform.algorithm.catalog;

import com.baomidou.mybatisplus.core.toolkit.IdWorker;
import com.streamfusion.platform.audit.pojo.dto.AuditContextDto;
import com.streamfusion.platform.audit.service.AuditService;
import com.streamfusion.platform.common.exception.BusinessException;
import com.streamfusion.platform.common.exception.ErrorCode;
import com.streamfusion.platform.common.pojo.dto.PageQueryDto;
import com.streamfusion.platform.common.pojo.vo.PageResultVo;
import com.streamfusion.platform.common.util.PlatformTime;
import com.streamfusion.platform.common.util.SqlPatterns;
import com.streamfusion.platform.system.access.service.AccessWriteLock;
import com.streamfusion.platform.system.auth.security.ModuleAuthorizationService;
import com.streamfusion.platform.system.auth.service.CurrentUserService;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Repository;

@Repository
@RequiredArgsConstructor
class CatalogRepository {
    private static final String SCENE =
            """
            SELECT s.id,s.scenario_code,s.name,c.code AS category,c.name AS category_name,s.enabled,s.version,
                   s.created_by,s.updated_by,s.created_at,s.updated_at
            FROM algo_scenario s
            JOIN algo_scenario_category c ON c.code=s.category
            """;
    private static final String CATEGORY_FIELDS =
            """
            c.id,c.code,c.name,c.version,
            (SELECT COUNT(*) FROM algo_scenario s WHERE s.category=c.code) AS usage_count
            """;
    private final JdbcTemplate db;
    private final AccessWriteLock coordination;
    private final CurrentUserService current;
    private final ModuleAuthorizationService authorization;
    private final AuditService audit;
    private final Clock clock;

    long actorForWrite() {
        coordination.acquire();
        long actor = current.requireNormal().getId();
        authorization.recheckCurrentRequest(actor);
        return actor;
    }

    void audit(
            long actor,
            String type,
            long id,
            String action,
            AuditContextDto context,
            Map<String, ?> changes) {
        audit.record(actor, type, id, action, "SUCCESS", null, context, changes);
    }

    LocalDateTime now() {
        return PlatformTime.now(clock);
    }

    long newId() {
        return IdWorker.getId();
    }

    int update(String sql, Object... arguments) {
        return db.update(sql, arguments);
    }

    CatalogModels.Scene scene(long id) {
        return required(db.query(SCENE + " WHERE s.id=?", this::sceneRow, id));
    }

    CatalogModels.Scene lockScene(long id) {
        required(
                db.queryForList(
                        "SELECT id FROM algo_scenario WHERE id=? FOR UPDATE", Long.class, id));
        return scene(id);
    }

    private CatalogModels.Scene sceneRow(ResultSet r, int index) throws SQLException {
        return new CatalogModels.Scene(
                r.getString("id"),
                r.getString("scenario_code"),
                r.getString("name"),
                r.getString("category"),
                r.getString("category_name"),
                r.getBoolean("enabled"),
                r.getString("version"),
                r.getString("created_by"),
                r.getString("updated_by"),
                instant(r, "created_at"),
                instant(r, "updated_at"));
    }

    PageResultVo<CatalogModels.Scene> list(
            String keyword, String category, Boolean enabled, int page, int size) {
        List<Object> args = new ArrayList<>();
        String filter = " WHERE 1=1";
        if (keyword != null && !keyword.isBlank()) {
            if (CatalogRules.length(keyword) > 128) throw CatalogRules.invalid("keyword");
            filter += " AND (s.name LIKE ? ESCAPE '!' OR s.scenario_code LIKE ? ESCAPE '!')";
            String pattern = SqlPatterns.containsPattern(keyword.strip());
            args.add(pattern);
            args.add(pattern);
        }
        if (category != null && !category.isEmpty()) {
            filter += " AND s.category=?";
            args.add(CatalogRules.categoryCode(category, "category"));
        }
        if (enabled != null) {
            filter += " AND s.enabled=?";
            args.add(enabled);
        }
        return page(
                "SELECT COUNT(*) FROM algo_scenario s" + filter,
                SCENE + filter + " ORDER BY s.updated_at DESC,s.id DESC",
                args,
                this::sceneRow,
                page,
                size);
    }

    private <T> PageResultVo<T> page(
            String countQuery,
            String dataQuery,
            List<?> values,
            RowMapper<T> mapper,
            int page,
            int size) {
        if (page < 1) throw CatalogRules.invalid("page");
        if (size < 1 || size > PageQueryDto.MAX_SIZE) throw CatalogRules.invalid("size");
        long count = db.queryForObject(countQuery, Long.class, values.toArray());
        List<Object> args = new ArrayList<>(values);
        args.add(size);
        args.add(((long) page - 1) * size);
        return new PageResultVo<>(
                db.query(dataQuery + " LIMIT ? OFFSET ?", mapper, args.toArray()),
                page,
                size,
                count);
    }

    CatalogModels.Category category(long id) {
        return required(
                db.query(
                        "SELECT " + CATEGORY_FIELDS + " FROM algo_scenario_category c WHERE c.id=?",
                        this::categoryRow,
                        id));
    }

    CatalogModels.Category lockCategory(long id) {
        required(
                db.queryForList(
                        "SELECT id FROM algo_scenario_category WHERE id=? FOR UPDATE",
                        Long.class,
                        id));
        return category(id);
    }

    String requireCategoryCode(String code) {
        String checked = CatalogRules.categoryCode(code, "category");
        return db
                .queryForList(
                        "SELECT code FROM algo_scenario_category WHERE code=? FOR UPDATE",
                        String.class,
                        checked)
                .stream()
                .findFirst()
                .orElseThrow(() -> CatalogRules.invalid("category"));
    }

    PageResultVo<CatalogModels.Category> categories(String keyword, int page, int size) {
        return categoryPage(keyword, page, size, CATEGORY_FIELDS, this::categoryRow);
    }

    PageResultVo<CatalogModels.CategoryOption> categoryOptions(String keyword, int page, int size) {
        return categoryPage(
                keyword,
                page,
                size,
                "c.code,c.name",
                (r, row) ->
                        new CatalogModels.CategoryOption(r.getString("code"), r.getString("name")));
    }

    private <T> PageResultVo<T> categoryPage(
            String keyword, int page, int size, String projection, RowMapper<T> mapper) {
        String from = " FROM algo_scenario_category c";
        List<String> args = List.of();
        if (keyword != null && !keyword.isBlank()) {
            if (CatalogRules.length(keyword) > 128) throw CatalogRules.invalid("keyword");
            String pattern = SqlPatterns.containsPattern(keyword.strip());
            from += " WHERE c.code LIKE ? ESCAPE '!' OR c.name LIKE ? ESCAPE '!'";
            args = List.of(pattern, pattern);
        }
        return page(
                "SELECT COUNT(*)" + from,
                "SELECT " + projection + from + " ORDER BY c.id",
                args,
                mapper,
                page,
                size);
    }

    private CatalogModels.Category categoryRow(ResultSet r, int row) throws SQLException {
        return new CatalogModels.Category(
                r.getString("id"),
                r.getString("code"),
                r.getString("name"),
                r.getString("version"),
                r.getLong("usage_count"));
    }

    private static Instant instant(ResultSet r, String field) throws SQLException {
        return PlatformTime.toInstant(r.getObject(field, LocalDateTime.class));
    }

    private static <T> T required(List<T> rows) {
        if (rows.isEmpty()) throw BusinessException.error(ErrorCode.NOT_FOUND);
        return rows.getFirst();
    }
}
