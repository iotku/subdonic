package net.iotku.subdonic.admin;

import org.springframework.stereotype.Component;

/** Single place that decides whether a user/guild may act: bans first, then rate limits. */
@Component
public class AbuseControls {
    public enum Verdict { OK, BANNED, RATE_LIMITED }
    public enum Category { ACTION, SEARCH, BROWSE, CHAT, VOLUME }

    private static volatile AbuseControls instance;

    private final AbuseProperties props;
    private final BanList bans;
    private final RateLimiter limiter = new RateLimiter();

    public AbuseControls(AbuseProperties props, BanList bans) {
        this.props = props;
        this.bans = bans;
        instance = this;
    }

    /** For the (mostly static) bot code; null before the Spring context exists. */
    public static AbuseControls instance() { return instance; }

    public int maxQueue() { return props.maxQueue(); }

    public boolean isGuildBanned(long guildId) { return bans.isGuildBanned(guildId); }

    /** Ban check only (no rate limiting), for read-only requests such as polling. */
    public boolean isBanned(long userId, Long guildId, boolean botAdmin) {
        return !botAdmin && (bans.isUserBanned(userId) || (guildId != null && bans.isGuildBanned(guildId)));
    }

    /** @param botAdmin the bot's owner is never banned or limited */
    public Verdict check(long userId, Long guildId, Category category, boolean botAdmin) {
        if (botAdmin) return Verdict.OK;
        if (bans.isUserBanned(userId) || (guildId != null && bans.isGuildBanned(guildId))) return Verdict.BANNED;
        int limit = switch (category) {
            case ACTION, BROWSE -> props.actionsPerMinute();
            case SEARCH -> props.searchesPerMinute();
            case CHAT -> props.chatCommandsPerMinute();
            case VOLUME -> props.actionsPerMinute() * 10; // a dragged slider sends many updates
        };
        return limiter.tryAcquire(category + ":" + userId, limit, System.currentTimeMillis())
                ? Verdict.OK : Verdict.RATE_LIMITED;
    }
}
