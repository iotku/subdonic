package net.iotku.subdonic.admin;

import discord4j.common.util.Snowflake;
import discord4j.core.GatewayDiscordClient;
import discord4j.core.object.entity.Guild;
import net.iotku.subdonic.bot.Bot;
import net.iotku.subdonic.bot.GuildAudioManager;
import net.iotku.subdonic.web.GuildAccess;
import net.iotku.subdonic.web.PlayerService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.core.user.OAuth2User;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

import java.lang.management.ManagementFactory;
import java.time.Duration;
import java.util.*;

/** Operator tools: usage statistics, live guild overview, bans and forced actions. Bot owner only. */
@RestController
@RequestMapping("/web/api/admin")
public class AdminController {
    private static final Logger log = LoggerFactory.getLogger(AdminController.class);
    private static final Duration TIMEOUT = Duration.ofSeconds(5);

    public record BanRequest(String kind, String id, String reason) {}

    private final GuildAccess access;
    private final UsageLog usage;
    private final BanList bans;
    private final PlayerService players;

    public AdminController(GuildAccess access, UsageLog usage, BanList bans, PlayerService players) {
        this.access = access;
        this.usage = usage;
        this.bans = bans;
        this.players = players;
    }

    private long requireAdmin(OAuth2User user) {
        long id = Long.parseLong(user.getName());
        if (!access.isBotAdmin(id)) {
            UsageLog.log("web", id, user.getAttribute("username"), null, "denied", "admin");
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Bot admin only");
        }
        return id;
    }

    private static String guildName(long id) {
        GatewayDiscordClient c = Bot.getClient();
        if (c == null) return null;
        try {
            return c.getGuildById(Snowflake.of(id)).map(Guild::getName).block(TIMEOUT);
        } catch (RuntimeException e) {
            return null;
        }
    }

    private static List<Map<String, Object>> withGuildNames(List<Map<String, Object>> rows, String idKey) {
        return rows.stream().map(r -> {
            Map<String, Object> m = new LinkedHashMap<>(r);
            Object id = r.get(idKey);
            m.put("name", id instanceof Number n ? guildName(n.longValue()) : null);
            return m;
        }).toList();
    }

    @GetMapping("/overview")
    public Map<String, Object> overview(@AuthenticationPrincipal OAuth2User user, @RequestParam(defaultValue = "30") int days) {
        requireAdmin(user);
        int d = Math.max(1, Math.min(days, 365));
        Map<String, Object> out = new LinkedHashMap<>();
        Runtime rt = Runtime.getRuntime();
        GatewayDiscordClient client = Bot.getClient();
        Map<String, Object> system = new LinkedHashMap<>();
        system.put("uptimeSeconds", ManagementFactory.getRuntimeMXBean().getUptime() / 1000);
        system.put("memoryUsedMb", (rt.totalMemory() - rt.freeMemory()) / (1024 * 1024));
        system.put("guilds", client == null ? 0 : Optional.ofNullable(client.getGuilds().count().block(TIMEOUT)).orElse(0L));
        out.put("system", system);
        out.put("last24h", usage.totals(1));
        out.put("period", usage.totals(d));
        out.put("days", d);
        out.put("daily", usage.daily(Math.min(d, 60)));
        out.put("topUsers", usage.topUsers(d, 10));
        out.put("topGuilds", withGuildNames(usage.topGuilds(d, 10), "id"));
        out.put("topSongs", usage.topSongs(d, 10));
        return out;
    }

    /** Every guild the bot is in with live playback info. */
    @GetMapping("/guilds")
    public List<Map<String, Object>> guilds(@AuthenticationPrincipal OAuth2User user) {
        requireAdmin(user);
        GatewayDiscordClient client = Bot.getClient();
        if (client == null) return List.of();
        List<Guild> guilds = Optional.ofNullable(client.getGuilds().collectList().block(TIMEOUT)).orElse(List.of());
        return guilds.stream().map(g -> {
            PlayerService.PlayerState st = players.state(GuildAudioManager.of(g.getId()));
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("id", g.getId().asString());
            m.put("name", g.getName());
            m.put("members", g.getMemberCount());
            m.put("connected", st.connected());
            m.put("nowPlaying", st.nowPlaying() == null ? null : st.nowPlaying().artist() + " - " + st.nowPlaying().title());
            m.put("queued", st.queue().size());
            m.put("banned", bans.isGuildBanned(g.getId().asLong()));
            return m;
        }).toList();
    }

    /** @param filter "all", "blocked" (denied/banned/rate-limited) or an exact action name */
    @GetMapping("/events")
    public List<Map<String, Object>> events(@AuthenticationPrincipal OAuth2User user,
                                            @RequestParam(defaultValue = "all") String filter,
                                            @RequestParam(defaultValue = "100") int limit) {
        requireAdmin(user);
        int n = Math.max(1, Math.min(limit, 500));
        return usage.recent("all".equals(filter) ? null : filter, "blocked".equals(filter), n);
    }

    @GetMapping("/bans")
    public List<Map<String, Object>> bans(@AuthenticationPrincipal OAuth2User user) {
        requireAdmin(user);
        return bans.list();
    }

    @PostMapping("/bans")
    public List<Map<String, Object>> ban(@AuthenticationPrincipal OAuth2User user, @RequestBody BanRequest req) {
        long admin = requireAdmin(user);
        BanList.Kind kind;
        long id;
        try {
            kind = BanList.Kind.parse(req.kind());
            id = Long.parseLong(req.id());
        } catch (RuntimeException e) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "kind must be user|guild and id a Discord snowflake");
        }
        if (kind == BanList.Kind.USER && id == admin) throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "You can't ban yourself");
        bans.ban(kind, id, req.reason(), admin);
        log.warn("admin {} banned {} {} ({})", admin, kind, id, req.reason());
        UsageLog.log("admin", admin, user.getAttribute("username"), kind == BanList.Kind.GUILD ? id : null, "ban",
                kind + " " + id + (req.reason() == null ? "" : ": " + req.reason()));
        if (kind == BanList.Kind.GUILD) players.disconnect(GuildAudioManager.of(Snowflake.of(id)));
        return bans.list();
    }

    @DeleteMapping("/bans/{kind}/{id}")
    public List<Map<String, Object>> unban(@AuthenticationPrincipal OAuth2User user, @PathVariable String kind, @PathVariable long id) {
        long admin = requireAdmin(user);
        BanList.Kind k;
        try {
            k = BanList.Kind.parse(kind);
        } catch (RuntimeException e) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "kind must be user|guild");
        }
        if (!bans.unban(k, id)) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Not banned");
        UsageLog.log("admin", admin, user.getAttribute("username"), k == BanList.Kind.GUILD ? id : null, "unban", k + " " + id);
        return bans.list();
    }

    /** Clear the queue and leave the voice channel. */
    @PostMapping("/guilds/{guildId}/disconnect")
    public void disconnect(@AuthenticationPrincipal OAuth2User user, @PathVariable long guildId) {
        long admin = requireAdmin(user);
        UsageLog.log("admin", admin, user.getAttribute("username"), guildId, "force-disconnect", null);
        players.disconnect(GuildAudioManager.of(Snowflake.of(guildId)));
    }

    /** Remove the bot from a guild. */
    @PostMapping("/guilds/{guildId}/leave")
    public void leave(@AuthenticationPrincipal OAuth2User user, @PathVariable long guildId) {
        long admin = requireAdmin(user);
        GatewayDiscordClient client = Bot.getClient();
        if (client == null) throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "Bot offline");
        UsageLog.log("admin", admin, user.getAttribute("username"), guildId, "force-leave", null);
        players.disconnect(GuildAudioManager.of(Snowflake.of(guildId)));
        client.getGuildById(Snowflake.of(guildId)).flatMap(Guild::leave).block(TIMEOUT);
    }
}
