package net.iotku.subdonic.db;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.core.JdbcTemplate;
import org.sqlite.SQLiteDataSource;

import javax.sql.DataSource;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

/** Local SQLite database used for persistence (stats, audit, saved playback state). */
@Configuration
public class Database {
    private static final Logger log = LoggerFactory.getLogger(Database.class);

    @Bean
    public DataSource dataSource(@Value("${subdonic.db.path:data/subdonic.db}") String path) throws IOException {
        Path file = Path.of(path).toAbsolutePath();
        if (file.getParent() != null) Files.createDirectories(file.getParent());
        SQLiteDataSource ds = new SQLiteDataSource();
        ds.setUrl("jdbc:sqlite:" + file);
        ds.setEnforceForeignKeys(true);
        log.info("Using SQLite database at {}", file);
        return ds;
    }

    @Bean
    public JdbcTemplate jdbcTemplate(DataSource ds) {
        JdbcTemplate jdbc = new JdbcTemplate(ds);
        // Later phases add their tables here (keyed off schema_version).
        jdbc.execute("CREATE TABLE IF NOT EXISTS meta (key TEXT PRIMARY KEY, value TEXT NOT NULL)");
        jdbc.update("INSERT OR IGNORE INTO meta (key, value) VALUES ('schema_version', '1')");
        return jdbc;
    }
}
