package net.iotku.subdonic.admin;

import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.concurrent.*;

/**
 * Persistent usage/audit log in SQLite. Writes happen on a single background thread so command handling never
 * waits on disk. The bot's code is mostly static, so {@link #log} is a static entry point that is a no-op until
 * the Spring context exists (e.g. in unit tests).
 */
@Component
public class UsageLog {
    private static final Logger log = LoggerFactory.getLogger(UsageLog.class);
    private static volatile UsageLog instance;

    private final JdbcTemplate jdbc;
    private final AbuseProperties props;
    private final ThreadPoolExecutor writer = new ThreadPoolExecutor(1, 1, 0, TimeUnit.SECONDS,
            new ArrayBlockingQueue<>(5000), r -> {
                Thread t = new Thread(r, "usage-log");
                t.setDaemon(true);
                return t;
            }, new ThreadPoolExecutor.DiscardPolicy());

    public UsageLog(JdbcTemplate jdbc, AbuseProperties props) {
        this.jdbc = jdbc;
        this.props = props;
        instance = this;
        prune();
    }

    /** @param source "web", "chat", "admin" or "bot" */
    public static void log(String source, Long userId, String userName, Long guildId, String action, String detail) {
        UsageLog l = instance;
        if (l != null) l.write(source, userId, userName, guildId, action, detail);
    }

    void write(String source, Long userId, String userName, Long guildId, String action, String detail) {
        long ts = System.currentTimeMillis();
        String d = detail != null && detail.length() > 200 ? detail.substring(0, 200) : detail;
        writer.execute(() -> {
            try {
                jdbc.update("INSERT INTO events (ts, source, user_id, user_name, guild_id, action, detail) VALUES (?,?,?,?,?,?,?)",
                        ts, source, userId, userName, guildId, action, d);
            } catch (Exception e) {
                log.warn("Failed to record usage event: {}", e.toString());
            }
        });
    }

    /** Block until queued writes are done (tests, shutdown). */
    public void flush() throws InterruptedException, ExecutionException, TimeoutException {
        writer.submit(() -> {}).get(10, TimeUnit.SECONDS);
    }

    @PreDestroy
    void shutdown() {
        writer.shutdown();
        try { writer.awaitTermination(5, TimeUnit.SECONDS); } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
    }

    @Scheduled(fixedDelay = 6 * 3600 * 1000L, initialDelay = 3600 * 1000L)
    void prune() {
        long cutoff = System.currentTimeMillis() - props.retentionDays() * 86_400_000L;
        int n = jdbc.update("DELETE FROM events WHERE ts < ?", cutoff);
        if (n > 0) log.info("Pruned {} old usage events", n);
    }

    // ---- queries (admin dashboard) ----

    private static long since(int days) { return System.currentTimeMillis() - days * 86_400_000L; }

    public Map<String, Object> totals(int days) {
        return jdbc.queryForMap("""
                SELECT COUNT(*) AS events,
                       COUNT(DISTINCT user_id) AS users,
                       COUNT(DISTINCT guild_id) AS guilds,
                       COALESCE(SUM(action = 'track-start'), 0) AS tracks,
                       COALESCE(SUM(action IN ('denied', 'banned', 'rate-limited')), 0) AS blocked
                FROM events WHERE ts >= ?""", since(days));
    }

    /** Per-day counts of tracks played, user actions and blocked attempts. */
    public List<Map<String, Object>> daily(int days) {
        return jdbc.queryForList("""
                SELECT strftime('%Y-%m-%d', ts / 1000, 'unixepoch') AS day,
                       COALESCE(SUM(action = 'track-start'), 0) AS tracks,
                       COALESCE(SUM(action NOT IN ('track-start', 'denied', 'banned', 'rate-limited')), 0) AS actions,
                       COALESCE(SUM(action IN ('denied', 'banned', 'rate-limited')), 0) AS blocked
                FROM events WHERE ts >= ? GROUP BY day ORDER BY day""", since(days));
    }

    public List<Map<String, Object>> topUsers(int days, int limit) {
        return jdbc.queryForList("""
                SELECT user_id AS id, MAX(user_name) AS name, COUNT(*) AS count,
                       COALESCE(SUM(action IN ('denied', 'banned', 'rate-limited')), 0) AS blocked
                FROM events WHERE ts >= ? AND user_id IS NOT NULL AND source <> 'admin'
                GROUP BY user_id ORDER BY count DESC LIMIT ?""", since(days), limit);
    }

    public List<Map<String, Object>> topGuilds(int days, int limit) {
        return jdbc.queryForList("""
                SELECT guild_id AS id, COUNT(*) AS count,
                       COALESCE(SUM(action = 'track-start'), 0) AS tracks
                FROM events WHERE ts >= ? AND guild_id IS NOT NULL AND source <> 'admin'
                GROUP BY guild_id ORDER BY count DESC LIMIT ?""", since(days), limit);
    }

    public List<Map<String, Object>> topSongs(int days, int limit) {
        return jdbc.queryForList("""
                SELECT detail AS song, COUNT(*) AS count FROM events
                WHERE ts >= ? AND action = 'track-start' AND detail IS NOT NULL
                GROUP BY detail ORDER BY count DESC LIMIT ?""", since(days), limit);
    }

    /** @param action exact action to filter by, or null for everything; @param blockedOnly only denied/banned/rate-limited */
    public List<Map<String, Object>> recent(String action, boolean blockedOnly, int limit) {
        String where = blockedOnly ? "WHERE action IN ('denied', 'banned', 'rate-limited')"
                : action != null ? "WHERE action = ?" : "";
        String sql = "SELECT ts, source, user_id AS userId, user_name AS userName, guild_id AS guildId, action, detail FROM events "
                + where + " ORDER BY id DESC LIMIT ?";
        return action != null && !blockedOnly ? jdbc.queryForList(sql, action, limit) : jdbc.queryForList(sql, limit);
    }

    public static Instant epoch(long ms) { return Instant.ofEpochMilli(ms); }
}
