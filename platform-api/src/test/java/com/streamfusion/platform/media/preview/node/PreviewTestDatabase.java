package com.streamfusion.platform.media.preview.node;

import com.streamfusion.platform.support.IdentitySchema;
import java.sql.DriverManager;
import java.util.UUID;
import javax.sql.DataSource;
import org.h2.jdbcx.JdbcDataSource;
import org.springframework.core.io.FileSystemResource;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;

final class PreviewTestDatabase {
    private PreviewTestDatabase() {}

    static DataSource create() throws Exception {
        if (!"true".equals(System.getenv("SF_PREVIEW_MYSQL_TEST"))) {
            var data = new JdbcDataSource();
            data.setURL(
                    "jdbc:h2:mem:"
                            + UUID.randomUUID()
                            + ";MODE=MySQL;DB_CLOSE_DELAY=-1;LOCK_TIMEOUT=10000");
            IdentitySchema.initialize(data);
            return data;
        }
        String database = "sf_s3_jdbc_" + UUID.randomUUID().toString().replace("-", "");
        String origin = "jdbc:mysql://127.0.0.1:33317/";
        try (var connection = DriverManager.getConnection(origin, "root", "");
                var statement = connection.createStatement()) {
            statement.execute("CREATE DATABASE " + database);
        }
        var data = new DriverManagerDataSource(origin + database, "root", "");
        var schema =
                new ResourceDatabasePopulator(new FileSystemResource("sql/streamfusion-mysql.sql"));
        schema.setSqlScriptEncoding("UTF-8");
        schema.execute(data);
        return data;
    }
}
