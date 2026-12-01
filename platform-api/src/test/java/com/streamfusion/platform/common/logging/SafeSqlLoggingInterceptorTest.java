package com.streamfusion.platform.common.logging;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.baomidou.mybatisplus.annotation.DbType;
import com.baomidou.mybatisplus.annotation.TableName;
import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.MybatisSqlSessionFactoryBuilder;
import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.baomidou.mybatisplus.extension.plugins.MybatisPlusInterceptor;
import com.baomidou.mybatisplus.extension.plugins.inner.PaginationInnerInterceptor;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.streamfusion.platform.common.config.MybatisPlusConfiguration;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.sql.Connection;
import java.sql.SQLException;
import java.sql.SQLIntegrityConstraintViolationException;
import java.sql.Statement;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.apache.ibatis.cursor.Cursor;
import org.apache.ibatis.executor.parameter.ParameterHandler;
import org.apache.ibatis.executor.statement.StatementHandler;
import org.apache.ibatis.mapping.BoundSql;
import org.apache.ibatis.mapping.Environment;
import org.apache.ibatis.mapping.MappedStatement;
import org.apache.ibatis.mapping.ParameterMapping;
import org.apache.ibatis.mapping.SqlCommandType;
import org.apache.ibatis.plugin.Invocation;
import org.apache.ibatis.session.Configuration;
import org.apache.ibatis.session.ResultHandler;
import org.apache.ibatis.session.SqlSession;
import org.apache.ibatis.session.SqlSessionFactory;
import org.apache.ibatis.transaction.jdbc.JdbcTransactionFactory;
import org.h2.jdbcx.JdbcDataSource;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

class SafeSqlLoggingInterceptorTest {

    @Test
    void routesChannelsSplitsCountersAndInlinesExecutableSql() throws Throwable {
        Logger safeRoot = (Logger) LoggerFactory.getLogger("sql.safe");
        Logger guardRoot = (Logger) LoggerFactory.getLogger("sql.guard");
        Logger bgRoot = (Logger) LoggerFactory.getLogger("sql.bg");
        Level prevSafe = safeRoot.getLevel();
        Level prevGuard = guardRoot.getLevel();
        Level prevBg = bgRoot.getLevel();
        safeRoot.setLevel(Level.DEBUG);
        guardRoot.setLevel(Level.INFO);
        bgRoot.setLevel(Level.INFO);

        var safeAppender = attach(safeRoot);
        var guardAppender = attach(guardRoot);
        var bgAppender = attach(bgRoot);
        try {
            var interceptor = new SafeSqlLoggingInterceptor(SqlLoggingProperties.defaults());

            // 1. Background SQL -> sql.bg.<SimpleMapper>, silent at INFO
            invokeQuery(
                    interceptor,
                    "com.streamfusion.platform.storage.tasks.mapper.StorageTaskMapper.selectList",
                    "SELECT id FROM storage_task WHERE status = ?",
                    List.of("status"),
                    Map.of("status", "QUEUED"),
                    List.of("row-1"));
            assertThat(safeAppender.list).isEmpty();
            assertThat(guardAppender.list).isEmpty();
            assertThat(bgAppender.list).isEmpty();

            // 2. Inside HTTP scope: guard phase -> guardCount, business phase -> businessCount
            var stats = new SqlLogContext.RequestStats();
            var scope = SqlLogContext.enterHttpScope(stats);
            MDC.put("traceId", "a".repeat(32));
            try {
                try (var ignored = SqlLogContext.enterGuardScope()) {
                    invokeQuery(
                            interceptor,
                            "com.streamfusion.platform.system.auth.guard.mapper.IpBlockMapper.find",
                            "SELECT * FROM sys_ip_block WHERE source_ip = ?",
                            List.of("ip"),
                            Map.of("ip", "127.0.0.1"),
                            List.of());
                    invokeQuery(
                            interceptor,
                            "com.streamfusion.platform.system.access.mapper.AccessMapper.hasModuleAccess",
                            "SELECT 1 FROM sys_role_menu WHERE user_id = ? AND module = ?",
                            List.of("userId", "module"),
                            Map.of("userId", 1L, "module", "camera"),
                            List.of(true));
                    invokeQuery(
                            interceptor,
                            "com.streamfusion.platform.system.user.mapper.UserMapper.selectById",
                            "SELECT id, status FROM sys_user WHERE id = ?",
                            List.of("id"),
                            1L,
                            List.of("u1"));
                }
                // Business UserMapper.selectById outside guard phase is counted & logged as
                // sql.safe!
                invokeQuery(
                        interceptor,
                        "com.streamfusion.platform.system.user.mapper.UserMapper.selectById",
                        "SELECT id, username FROM sys_user WHERE id = ?",
                        List.of("id"),
                        2002L,
                        List.of("target-user"));
                invokeQuery(
                        interceptor,
                        "com.streamfusion.platform.camera.device.mapper.CameraDeviceMapper.selectPage",
                        "SELECT id, name\nFROM camera_device\nWHERE status = ?\nORDER BY id DESC LIMIT ?",
                        List.of("status", "limit"),
                        Map.of("status", "ACTIVE", "limit", 20),
                        List.of("c1", "c2"));
            } finally {
                MDC.remove("traceId");
                SqlLogContext.exitHttpScope(scope);
            }

            assertThat(stats.guardCount()).isEqualTo(3);
            assertThat(stats.businessCount()).isEqualTo(2);
            assertThat(guardAppender.list).isEmpty();
            assertThat(safeAppender.list).hasSize(2);
            assertThat(safeAppender.list.get(0).getLoggerName()).isEqualTo("sql.safe.UserMapper");
            assertThat(safeAppender.list.get(0).getFormattedMessage()).contains("WHERE id = 2002");
            ILoggingEvent event = safeAppender.list.get(1);
            assertThat(event.getLoggerName()).isEqualTo("sql.safe.CameraDeviceMapper");
            assertThat(event.getLevel()).isEqualTo(Level.DEBUG);
            assertThat(event.getFormattedMessage())
                    .startsWith("SQL [")
                    .contains(
                            "rows=2] CameraDeviceMapper.selectPage | SELECT id, name FROM camera_device WHERE status = 'ACTIVE' ORDER BY id DESC LIMIT 20");
            assertThat(event.getMDCPropertyMap()).containsEntry("traceId", "a".repeat(32));

            // 3. Turning sql.guard to DEBUG enables guard SQL with visible numeric ID
            guardRoot.setLevel(Level.DEBUG);
            var scope2 = SqlLogContext.enterHttpScope(new SqlLogContext.RequestStats());
            try (var ignored = SqlLogContext.enterGuardScope()) {
                invokeQuery(
                        interceptor,
                        "com.streamfusion.platform.system.user.mapper.UserMapper.selectById",
                        "SELECT id, status FROM sys_user WHERE id = ?",
                        List.of("id"),
                        1001L,
                        List.of("u1"));
            } finally {
                SqlLogContext.exitHttpScope(scope2);
            }
            assertThat(guardAppender.list).hasSize(1);
            assertThat(guardAppender.list.get(0).getLoggerName()).isEqualTo("sql.guard.UserMapper");
            assertThat(guardAppender.list.get(0).getFormattedMessage())
                    .contains(
                            "UserMapper.selectById | SELECT id, status FROM sys_user WHERE id = 1001");
        } finally {
            safeRoot.detachAppender(safeAppender);
            guardRoot.detachAppender(guardAppender);
            bgRoot.detachAppender(bgAppender);
            safeRoot.setLevel(prevSafe);
            guardRoot.setLevel(prevGuard);
            bgRoot.setLevel(prevBg);
        }
    }

    @Test
    void preservesPrimaryKeyIdsWhileRedactingSecretFieldsBytesAndEmbeddedCredentials()
            throws Throwable {
        Logger safeRoot = (Logger) LoggerFactory.getLogger("sql.safe");
        Level prevSafe = safeRoot.getLevel();
        safeRoot.setLevel(Level.DEBUG);
        var appender = attach(safeRoot);
        var scope = SqlLogContext.enterHttpScope(new SqlLogContext.RequestStats());
        try {
            var interceptor = new SafeSqlLoggingInterceptor(SqlLoggingProperties.defaults());

            // 1. Primary key IDs on CameraCredentialMapper.selectByIds MUST be visible (not
            // blanket-redacted!)
            invokeQuery(
                    interceptor,
                    "com.streamfusion.platform.camera.source.mapper.CameraCredentialMapper.selectByIds",
                    "SELECT id, source_id, purpose, secret_ciphertext FROM camera_source_credential WHERE id IN ( ? , ? )",
                    List.of("id1", "id2"),
                    Map.of("id1", 101L, "id2", 102L),
                    List.of("c1", "c2"));

            // 2. UserMapper.changePassword keeps numeric id & sessionVersion visible while
            // redacting hashes
            invokeUpdate(
                    interceptor,
                    "com.streamfusion.platform.system.user.mapper.UserMapper.changePassword",
                    "UPDATE sys_user SET password = ? WHERE id = ? AND password = ? AND session_version = ?",
                    List.of("newHash", "id", "expectedHash", "expectedSessionVersion"),
                    Map.of(
                            "newHash",
                            "$2b$12$" + "A".repeat(53),
                            "id",
                            10L,
                            "expectedHash",
                            "$2b$12$" + "B".repeat(53),
                            "expectedSessionVersion",
                            3L),
                    1);

            // 3. Sensitive property name + embedded RTSP URL + byte[] + literal '?' inside REGEXP
            invokeQuery(
                    interceptor,
                    "com.streamfusion.platform.camera.device.mapper.CameraProfileMapper.statusRepresentatives",
                    "SELECT id FROM camera_stream_profile WHERE label REGEXP '(^|[^a-z])sub[ -]?stream([^a-z]|$)' AND endpoint = ? AND api_token = ? AND digest = ? AND channel_id = ?",
                    List.of("endpoint", "apiToken", "digest", "channelId"),
                    Map.of(
                            "endpoint",
                            "rtsp://admin:SuperSecret!@10.0.0.9:554/main",
                            "apiToken",
                            "raw-secret-token",
                            "digest",
                            new byte[] {1, 2, 3, 4},
                            "channelId",
                            42L),
                    List.of(1L));

            assertThat(appender.list).hasSize(3);

            assertThat(appender.list.get(0).getFormattedMessage())
                    .contains("CameraCredentialMapper.selectByIds")
                    .contains("WHERE id IN (101, 102)")
                    .doesNotContain("[REDACTED]");

            assertThat(appender.list.get(1).getFormattedMessage())
                    .contains(
                            "UPDATE sys_user SET password = [REDACTED] WHERE id = 10 AND password = [REDACTED] AND session_version = 3")
                    .doesNotContain("$2b$12$");

            assertThat(appender.list.get(2).getFormattedMessage())
                    .contains(
                            "REGEXP '(^|[^a-z])sub[ -]?stream([^a-z]|$)'",
                            "endpoint = 'rtsp://[REDACTED]@10.0.0.9:554/main'",
                            "api_token = [REDACTED]",
                            "digest = '<bytes:4>'",
                            "channel_id = 42")
                    .doesNotContain("SuperSecret!", "raw-secret-token");

            // 4. Generic MyBatis-Plus LambdaUpdateWrapper (MPGENVAL*) with single-quote password &
            // suffixed secret column
            invokeUpdate(
                    interceptor,
                    "com.streamfusion.platform.system.user.mapper.UserMapper.update",
                    "UPDATE sys_user SET password = ?, token_hash = ?, version = version + 1 WHERE id = ?",
                    List.of(
                            "ew.paramNameValuePairs.MPGENVAL1",
                            "ew.paramNameValuePairs.MPGENVAL2",
                            "ew.paramNameValuePairs.MPGENVAL3"),
                    Map.of(
                            "ew",
                            Map.of(
                                    "paramNameValuePairs",
                                    Map.of(
                                            "MPGENVAL1",
                                            "O'ReillySecret!",
                                            "MPGENVAL2",
                                            "sha256-raw-digest",
                                            "MPGENVAL3",
                                            99L))),
                    1);
            assertThat(appender.list.get(3).getFormattedMessage())
                    .contains(
                            "UPDATE sys_user SET password = [REDACTED], token_hash = [REDACTED], version = version + 1 WHERE id = 99")
                    .doesNotContain("ReillySecret", "sha256-raw-digest");
        } finally {
            SqlLogContext.exitHttpScope(scope);
            safeRoot.detachAppender(appender);
            safeRoot.setLevel(prevSafe);
        }
    }

    @Test
    void foldsLongProjectionsAtDebugWhileKeepingSlowAndErrorSqlUncompacted() throws Throwable {
        String longSelect =
                "SELECT CASE WHEN c.device_id IS NULL THEN CONCAT('c', c.id) ELSE CONCAT('d', c.device_id) END AS group_key, "
                        + "COALESCE(NULLIF(d.local_name, ''), s.name) AS display_name, "
                        + "SUM(CASE WHEN c.lifecycle = 'ENABLED' THEN 1 ELSE 0 END) AS enabled_count, "
                        + "SUM(CASE WHEN c.lifecycle = 'DISABLED' THEN 1 ELSE 0 END) AS disabled_count "
                        + "FROM camera_channel c JOIN camera_source s ON s.id = c.source_id LEFT JOIN camera_device d ON d.id = c.device_id "
                        + "WHERE c.lifecycle = ? "
                        + "GROUP BY CASE WHEN c.device_id IS NULL THEN CONCAT('c', c.id) ELSE CONCAT('d', c.device_id) END, "
                        + "COALESCE(NULLIF(d.local_name, ''), s.name), s.id, d.manufacturer "
                        + "ORDER BY MAX(c.created_at) DESC LIMIT ?";

        Logger safeRoot = (Logger) LoggerFactory.getLogger("sql.safe");
        Logger bgRoot = (Logger) LoggerFactory.getLogger("sql.bg");
        Level prevSafe = safeRoot.getLevel();
        Level prevBg = bgRoot.getLevel();
        safeRoot.setLevel(Level.DEBUG);
        bgRoot.setLevel(Level.INFO);
        var safeAppender = attach(safeRoot);
        var bgAppender = attach(bgRoot);
        var scope = SqlLogContext.enterHttpScope(new SqlLogContext.RequestStats());
        try {
            // 1. DEBUG mode compacts long SELECT & GROUP BY while preserving FROM/JOIN/WHERE/LIMIT
            var normalInterceptor = new SafeSqlLoggingInterceptor(SqlLoggingProperties.defaults());
            invokeQuery(
                    normalInterceptor,
                    "com.streamfusion.platform.camera.device.mapper.CameraChannelMapper.pageDeviceGroups",
                    longSelect,
                    List.of("lifecycle", "limit"),
                    Map.of("lifecycle", "ENABLED", "limit", 20),
                    List.of("r1"));

            assertThat(safeAppender.list).hasSize(1);
            assertThat(safeAppender.list.get(0).getFormattedMessage())
                    .contains(
                            "SELECT /* 4 cols */ FROM camera_channel c JOIN camera_source s",
                            "WHERE c.lifecycle = 'ENABLED'",
                            "ORDER BY MAX(c.created_at) DESC LIMIT 20");
        } finally {
            SqlLogContext.exitHttpScope(scope);
        }

        try {
            // 2. SLOW_SQL (WARN) and SQL_ERROR (ERROR) emit full uncompacted SQL even on INFO
            // channel
            var slowInterceptor =
                    new SafeSqlLoggingInterceptor(
                            new SqlLoggingProperties(true, 1L, true, 2048, 256));
            invokeSlowQuery(
                    slowInterceptor,
                    "com.streamfusion.platform.storage.tasks.mapper.StorageTaskMapper.selectList",
                    longSelect,
                    List.of("lifecycle", "limit"),
                    Map.of("lifecycle", "ENABLED", "limit", 20),
                    15L);

            assertThat(bgAppender.list).hasSize(1);
            assertThat(bgAppender.list.get(0).getLevel()).isEqualTo(Level.WARN);
            assertThat(bgAppender.list.get(0).getFormattedMessage())
                    .startsWith("SLOW_SQL [")
                    .contains("AS group_key", "WHERE c.lifecycle = 'ENABLED'", "LIMIT 20")
                    .doesNotContain("/* 4 cols */");

            bgAppender.list.clear();
            assertThatThrownBy(
                            () ->
                                    invokeFailingUpdate(
                                            slowInterceptor,
                                            "com.streamfusion.platform.storage.tasks.mapper.StorageTaskMapper.insert",
                                            "INSERT INTO storage_task (id) VALUES (?)",
                                            List.of("id"),
                                            Map.of("id", 99L),
                                            new SQLIntegrityConstraintViolationException(
                                                    "Duplicate entry")))
                    .isInstanceOf(InvocationTargetException.class)
                    .hasCauseInstanceOf(SQLIntegrityConstraintViolationException.class);

            assertThat(bgAppender.list).hasSize(1);
            assertThat(bgAppender.list.get(0).getLevel()).isEqualTo(Level.ERROR);
            assertThat(bgAppender.list.get(0).getFormattedMessage())
                    .startsWith("SQL_ERROR [")
                    .contains(
                            "error=SQLIntegrityConstraintViolationException] StorageTaskMapper.insert | INSERT INTO storage_task (id) VALUES (99)");
        } finally {
            safeRoot.detachAppender(safeAppender);
            bgRoot.detachAppender(bgAppender);
            safeRoot.setLevel(prevSafe);
            bgRoot.setLevel(prevBg);
        }
    }

    @Test
    void worksEndToEndWithRealMybatisPlusPaginationAndH2() throws Exception {
        var ds = new JdbcDataSource();
        ds.setURL(
                "jdbc:h2:mem:sql_log_"
                        + UUID.randomUUID().toString().replace("-", "")
                        + ";MODE=MySQL;DB_CLOSE_DELAY=-1");
        ds.setUser("sa");
        ds.setPassword("");

        try (Connection conn = ds.getConnection();
                Statement st = conn.createStatement()) {
            st.execute(
                    "CREATE TABLE test_sql_device (id BIGINT PRIMARY KEY, name VARCHAR(64), status VARCHAR(32))");
            st.execute(
                    "INSERT INTO test_sql_device (id, name, status) VALUES (1, 'Cam-A', 'ACTIVE')");
            st.execute(
                    "INSERT INTO test_sql_device (id, name, status) VALUES (2, 'Cam-B', 'ACTIVE')");
            st.execute(
                    "INSERT INTO test_sql_device (id, name, status) VALUES (3, 'Cam-C', 'OFFLINE')");
        }

        var mpInterceptor = new MybatisPlusInterceptor();
        mpInterceptor.addInnerInterceptor(new PaginationInnerInterceptor(DbType.MYSQL));
        var sqlInterceptor = new SafeSqlLoggingInterceptor(SqlLoggingProperties.defaults());

        var config =
                new MybatisConfiguration(new Environment("test", new JdbcTransactionFactory(), ds));
        config.setMapUnderscoreToCamelCase(true);
        config.addInterceptor(mpInterceptor);
        config.addInterceptor(sqlInterceptor);
        config.addMapper(TestDeviceMapper.class);
        SqlSessionFactory factory = new MybatisSqlSessionFactoryBuilder().build(config);
        assertThat(factory).isNotNull();

        Logger safeRoot = (Logger) LoggerFactory.getLogger("sql.safe");
        Level prev = safeRoot.getLevel();
        safeRoot.setLevel(Level.DEBUG);
        var appender = attach(safeRoot);
        var stats = new SqlLogContext.RequestStats();
        var scope = SqlLogContext.enterHttpScope(stats);
        try (SqlSession session = factory.openSession(true)) {
            TestDeviceMapper mapper = session.getMapper(TestDeviceMapper.class);
            var page =
                    mapper.selectPage(
                            new Page<>(1, 1),
                            new QueryWrapper<TestDeviceEntity>()
                                    .eq("status", "ACTIVE")
                                    .orderByAsc("id"));
            assertThat(page.getTotal()).isEqualTo(2L);
            assertThat(page.getRecords()).hasSize(1);
            assertThat(page.getRecords().get(0).name).isEqualTo("Cam-A");

            int updated = mapper.updateById(new TestDeviceEntity(1L, "Cam-A-Updated", "ACTIVE"));
            assertThat(updated).isEqualTo(1);

            assertThatThrownBy(() -> mapper.insert(new TestDeviceEntity(1L, "Dup", "ACTIVE")))
                    .isInstanceOf(Exception.class);
        } finally {
            SqlLogContext.exitHttpScope(scope);
            safeRoot.detachAppender(appender);
            safeRoot.setLevel(prev);
        }

        assertThat(stats.businessCount()).isEqualTo(4);
        assertThat(stats.guardCount()).isZero();
        assertThat(appender.list).hasSize(4);
        // 1. Pagination count query with inlined parameter
        assertThat(appender.list.get(0).getFormattedMessage())
                .contains(
                        "rows=1] TestDeviceMapper.selectList_mpCount", "WHERE (status = 'ACTIVE')");
        // 2. Paginated data query with inlined LIMIT 1
        assertThat(appender.list.get(1).getFormattedMessage())
                .contains(
                        "rows=1] TestDeviceMapper.selectList",
                        "WHERE (status = 'ACTIVE') ORDER BY id ASC LIMIT 1");
        // 3. UPDATE statement with inlined literals
        assertThat(appender.list.get(2).getFormattedMessage())
                .contains(
                        "updates=1] TestDeviceMapper.updateById",
                        "UPDATE test_sql_device SET name='Cam-A-Updated', status='ACTIVE' WHERE id=1");
        // 4. Failed duplicate-key INSERT logged at ERROR with executable SQL
        assertThat(appender.list.get(3).getLevel()).isEqualTo(Level.ERROR);
        assertThat(appender.list.get(3).getFormattedMessage())
                .startsWith("SQL_ERROR [")
                .contains(
                        "error=JdbcSQLIntegrityConstraintViolationException] TestDeviceMapper.insert",
                        "INSERT INTO test_sql_device",
                        "'Dup'");
    }

    @Test
    void registersInterceptorBeanOnlyWhenEnabled() {
        var runner =
                new ApplicationContextRunner()
                        .withUserConfiguration(MybatisPlusConfiguration.class);
        runner.run(
                context -> {
                    assertThat(context).hasSingleBean(MybatisPlusInterceptor.class);
                    assertThat(context).doesNotHaveBean(SafeSqlLoggingInterceptor.class);
                });
        runner.withPropertyValues(
                        "platform.logging.sql.enabled=true",
                        "platform.logging.sql.slow-threshold-ms=150",
                        "platform.logging.sql.compact-sql=false",
                        "platform.logging.sql.max-sql-length=1024")
                .run(
                        context -> {
                            assertThat(context).hasSingleBean(MybatisPlusInterceptor.class);
                            assertThat(context).hasSingleBean(SafeSqlLoggingInterceptor.class);
                            SqlLoggingProperties props =
                                    context.getBean(SqlLoggingProperties.class);
                            assertThat(props.enabled()).isTrue();
                            assertThat(props.slowThresholdMs()).isEqualTo(150L);
                            assertThat(props.compactSql()).isFalse();
                            assertThat(props.maxSqlLength()).isEqualTo(1024);
                        });
    }

    private static ListAppender<ILoggingEvent> attach(Logger logger) {
        var appender = new ListAppender<ILoggingEvent>();
        appender.start();
        logger.addAppender(appender);
        return appender;
    }

    private static void invokeQuery(
            SafeSqlLoggingInterceptor interceptor,
            String statementId,
            String sql,
            List<String> paramProps,
            Object paramObj,
            List<Object> rows)
            throws Throwable {
        var handler =
                new StubStatementHandler(statementId, sql, paramProps, paramObj, rows, 0, 0L, null);
        Method method =
                StatementHandler.class.getMethod("query", Statement.class, ResultHandler.class);
        interceptor.intercept(new Invocation(handler, method, new Object[] {null, null}));
    }

    private static void invokeSlowQuery(
            SafeSqlLoggingInterceptor interceptor,
            String statementId,
            String sql,
            List<String> paramProps,
            Object paramObj,
            long delayMs)
            throws Throwable {
        var handler =
                new StubStatementHandler(
                        statementId, sql, paramProps, paramObj, List.of("row"), 0, delayMs, null);
        Method method =
                StatementHandler.class.getMethod("query", Statement.class, ResultHandler.class);
        interceptor.intercept(new Invocation(handler, method, new Object[] {null, null}));
    }

    private static void invokeUpdate(
            SafeSqlLoggingInterceptor interceptor,
            String statementId,
            String sql,
            List<String> paramProps,
            Object paramObj,
            int updates)
            throws Throwable {
        var handler =
                new StubStatementHandler(
                        statementId, sql, paramProps, paramObj, List.of(), updates, 0L, null);
        Method method = StatementHandler.class.getMethod("update", Statement.class);
        interceptor.intercept(new Invocation(handler, method, new Object[] {null}));
    }

    private static void invokeFailingUpdate(
            SafeSqlLoggingInterceptor interceptor,
            String statementId,
            String sql,
            List<String> paramProps,
            Object paramObj,
            SQLException failure)
            throws Throwable {
        var handler =
                new StubStatementHandler(
                        statementId, sql, paramProps, paramObj, List.of(), 0, 0L, failure);
        Method method = StatementHandler.class.getMethod("update", Statement.class);
        interceptor.intercept(new Invocation(handler, method, new Object[] {null}));
    }

    @TableName("test_sql_device")
    public static class TestDeviceEntity {
        public Long id;
        public String name;
        public String status;

        public TestDeviceEntity() {}

        public TestDeviceEntity(Long id, String name, String status) {
            this.id = id;
            this.name = name;
            this.status = status;
        }
    }

    public interface TestDeviceMapper extends BaseMapper<TestDeviceEntity> {}

    @SuppressWarnings("unused")
    private static final class StubStatementHandler implements StatementHandler {
        private final Configuration configuration;
        private final MappedStatement mappedStatement;
        private final BoundSql boundSql;
        private final List<Object> rows;
        private final int updates;
        private final long delayMs;
        private final SQLException failure;

        StubStatementHandler(
                String statementId,
                String sql,
                List<String> paramProps,
                Object paramObj,
                List<Object> rows,
                int updates,
                long delayMs,
                SQLException failure) {
            this.configuration = new Configuration();
            this.mappedStatement =
                    new MappedStatement.Builder(
                                    configuration,
                                    statementId,
                                    parameterObject -> null,
                                    SqlCommandType.SELECT)
                            .build();
            List<ParameterMapping> mappings =
                    paramProps.stream()
                            .map(
                                    p ->
                                            new ParameterMapping.Builder(
                                                            configuration, p, Object.class)
                                                    .build())
                            .toList();
            this.boundSql = new BoundSql(configuration, sql, mappings, paramObj);
            this.rows = rows;
            this.updates = updates;
            this.delayMs = delayMs;
            this.failure = failure;
        }

        @Override
        public Statement prepare(Connection connection, Integer transactionTimeout) {
            return null;
        }

        @Override
        public void parameterize(Statement statement) {}

        @Override
        public void batch(Statement statement) {}

        @Override
        public int update(Statement statement) throws SQLException {
            if (failure != null) throw failure;
            return updates;
        }

        @Override
        @SuppressWarnings("unchecked")
        public <E> List<E> query(Statement statement, ResultHandler resultHandler)
                throws SQLException {
            if (delayMs > 0) {
                try {
                    Thread.sleep(delayMs);
                } catch (InterruptedException ex) {
                    Thread.currentThread().interrupt();
                }
            }
            if (failure != null) throw failure;
            return (List<E>) rows;
        }

        @Override
        public <E> Cursor<E> queryCursor(Statement statement) {
            return null;
        }

        @Override
        public BoundSql getBoundSql() {
            return boundSql;
        }

        @Override
        public ParameterHandler getParameterHandler() {
            return null;
        }
    }
}
