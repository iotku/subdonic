package net.iotku.subdonic.db;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.core.JdbcTemplate;
import org.sqlite.SQLiteConfig;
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
        SQLiteConfig cfg = new SQLiteConfig();
        cfg.setJournalMode(SQLiteConfig.JournalMode.WAL); // readers don't block the usage-log writer
        cfg.setBusyTimeout(5000);
        SQLiteDataSource ds = new SQLiteDataSource(cfg);
        ds.setUrl("jdbc:sqlite:" + file);
        ds.setEnforceForeignKeys(true);
        log.info("Using SQLite database at {}", file);
        return ds;
    }

    @Bean
    public JdbcTemplate jdbcTemplate(DataSource ds) {
        JdbcTemplate jdbc = new JdbcTemplate(ds);
        jdbc.execute("CREATE TABLE IF NOT EXISTS meta (key TEXT PRIMARY KEY, value TEXT NOT NULL)");
        // Usage / audit log (ts = epoch millis)
        jdbc.execute("""
                CREATE TABLE IF NOT EXISTS events (
                  id INTEGER PRIMARY KEY AUTOINCREMENT,
                  ts INTEGER NOT NULL,
                  source TEXT NOT NULL,
                  user_id INTEGER,
                  user_name TEXT,
                  guild_id INTEGER,
                  action TEXT NOT NULL,
                  detail TEXT)""");
        jdbc.execute("CREATE INDEX IF NOT EXISTS idx_events_ts ON events (ts)");
        jdbc.execute("CREATE INDEX IF NOT EXISTS idx_events_action_ts ON events (action, ts)");
        jdbc.execute("""
                CREATE TABLE IF NOT EXISTS bans (
                  kind TEXT NOT NULL CHECK (kind IN ('user', 'guild')),
                  id INTEGER NOT NULL,
                  reason TEXT,
                  created_at INTEGER NOT NULL,
                  created_by INTEGER,
                  PRIMARY KEY (kind, id))""");
        jdbc.update("INSERT OR REPLACE INTO meta (key, value) VALUES ('schema_version', '2')");
        return jdbc;
    }
}
