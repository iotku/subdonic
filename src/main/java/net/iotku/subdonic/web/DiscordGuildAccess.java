package net.iotku.subdonic.web;

import discord4j.common.util.Snowflake;
import discord4j.core.GatewayDiscordClient;
import discord4j.core.object.entity.Guild;
import discord4j.core.object.entity.Member;
import discord4j.core.object.entity.Role;
import discord4j.rest.util.Image;
import discord4j.rest.util.Permission;
import net.iotku.subdonic.bot.Bot;
import net.iotku.subdonic.bot.GuildAudioManager;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import reactor.core.publisher.Mono;

import java.time.Duration;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Checks membership with the bot's own gateway connection, so permissions reflect the current role state.
 * Results are cached briefly to avoid a Discord REST call on every poll.
 */
@Component
public class DiscordGuildAccess implements GuildAccess {
    private static final Logger log = LoggerFactory.getLogger(DiscordGuildAccess.class);
    private static final Duration TTL = Duration.ofSeconds(30);
    private static final Duration TIMEOUT = Duration.ofSeconds(5);

    private record Cached(boolean allowed, long expiresAtNanos) {}

    private final Bot bot;
    private final WebProperties props;
    private final ConcurrentHashMap<String, Cached> cache = new ConcurrentHashMap<>();

    public DiscordGuildAccess(Bot bot, WebProperties props) {
        this.bot = bot;
        this.props = props;
    }

    @Override
    public boolean isBotAdmin(long userId) {
        Long owner = bot.getOwnerId();
        return owner != null && owner == userId;
    }

    @Override
    public boolean canControl(long userId, long guildId) {
        GatewayDiscordClient client = Bot.getClient();
        if (client == null) return false;
        if (isBotAdmin(userId)) {
            return client.getGuildById(Snowflake.of(guildId)).hasElement().onErrorReturn(false).block(TIMEOUT) == Boolean.TRUE;
        }

        String key = userId + ":" + guildId;
        Cached hit = cache.get(key);
        long now = System.nanoTime();
        if (hit != null && now < hit.expiresAtNanos()) return hit.allowed();

        boolean allowed = Objects.equals(checkMember(client, userId, guildId).block(TIMEOUT.plusSeconds(1)), true);
        cache.put(key, new Cached(allowed, now + TTL.toNanos()));
        if (cache.size() > 10_000) cache.entrySet().removeIf(e -> now >= e.getValue().expiresAtNanos());
        return allowed;
    }

    private Mono<Boolean> checkMember(GatewayDiscordClient client, long userId, long guildId) {
        return client.getMemberById(Snowflake.of(guildId), Snowflake.of(userId))
                .flatMap(member -> hasRole(member).flatMap(role -> role ? Mono.just(true) : isGuildAdmin(member)))
                .defaultIfEmpty(false)
                .onErrorResume(e -> {
                    log.debug("Member check failed for {} in {}: {}", userId, guildId, e.toString());
                    return Mono.just(false);
                });
    }

    private Mono<Boolean> hasRole(Member member) {
        return member.getRoles().map(Role::getName).any(props.accessRole()::equalsIgnoreCase);
    }

    private Mono<Boolean> isGuildAdmin(Member member) {
        if (!props.allowGuildAdmins()) return Mono.just(false);
        return member.getBasePermissions().map(p -> p.contains(Permission.ADMINISTRATOR)); // owners get all permissions
    }

    @Override
    public List<GuildInfo> accessibleGuilds(long userId) {
        GatewayDiscordClient client = Bot.getClient();
        if (client == null) return List.of();
        List<Guild> guilds = client.getGuilds().collectList().block(TIMEOUT);
        if (guilds == null) return List.of();
        return guilds.stream()
                .filter(g -> canControl(userId, g.getId().asLong()))
                .map(g -> new GuildInfo(
                        g.getId().asString(),
                        g.getName(),
                        g.getIconUrl(Image.Format.PNG).orElse(null),
                        GuildAudioManager.of(g.getId()).getConnection().isPresent()))
                .toList();
    }
}
