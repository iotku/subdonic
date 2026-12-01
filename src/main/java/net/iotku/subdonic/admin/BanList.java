package net.iotku.subdonic.admin;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/** Banned users and guilds. Kept in memory for fast checks on every command, persisted in SQLite. */
@Component
public class BanList {
    public enum Kind {
        USER, GUILD;
        String db() { return name().toLowerCase(); }
        public static Kind parse(String s) { return valueOf(s.toUpperCase()); }
    }

    private final JdbcTemplate jdbc;
    private final Set<Long> users = ConcurrentHashMap.newKeySet();
    private final Set<Long> guilds = ConcurrentHashMap.newKeySet();

    public BanList(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
        jdbc.query("SELECT kind, id FROM bans", rs -> {
            set(Kind.parse(rs.getString("kind"))).add(rs.getLong("id"));
        });
    }

    private Set<Long> set(Kind kind) { return kind == Kind.USER ? users : guilds; }

    public boolean isUserBanned(long id) { return users.contains(id); }

    public boolean isGuildBanned(long id) { return guilds.contains(id); }

    public void ban(Kind kind, long id, String reason, long byUserId) {
        String r = reason != null && reason.length() > 200 ? reason.substring(0, 200) : reason;
        jdbc.update("INSERT OR REPLACE INTO bans (kind, id, reason, created_at, created_by) VALUES (?,?,?,?,?)",
                kind.db(), id, r, System.currentTimeMillis(), byUserId);
        set(kind).add(id);
    }

    public boolean unban(Kind kind, long id) {
        boolean removed = jdbc.update("DELETE FROM bans WHERE kind = ? AND id = ?", kind.db(), id) > 0;
        set(kind).remove(id);
        return removed;
    }

    public List<Map<String, Object>> list() {
        return jdbc.queryForList("SELECT kind, id, reason, created_at AS createdAt, created_by AS createdBy FROM bans ORDER BY created_at DESC");
    }
}
