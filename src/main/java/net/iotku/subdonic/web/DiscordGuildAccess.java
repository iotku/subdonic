package net.iotku.subdonic.web;

import discord4j.common.util.Snowflake;
import discord4j.core.GatewayDiscordClient;
import discord4j.core.object.entity.Guild;
import discord4j.core.object.entity.Member;
import discord4j.core.object.entity.Role;
import discord4j.core.object.entity.channel.AudioChannel;
import discord4j.core.retriever.EntityRetrievalStrategy;
import discord4j.rest.util.Image;
import discord4j.rest.util.Permission;
import discord4j.voice.VoiceConnection;
import net.iotku.subdonic.bot.Bot;
import net.iotku.subdonic.bot.GuildAudioManager;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import reactor.core.publisher.Mono;

import java.time.Duration;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Checks membership with the bot's own gateway connection, so permissions reflect the current role state.
 * Role/admin checks are cached briefly to avoid a Discord REST call on every poll; voice channel state is
 * read live from the gateway cache.
 */
@Component
public class DiscordGuildAccess implements GuildAccess {
    private static final Logger log = LoggerFactory.getLogger(DiscordGuildAccess.class);
    private static final Duration TTL = Duration.ofSeconds(30);
    private static final Duration TIMEOUT = Duration.ofSeconds(5);
    private static final Duration JOIN_TIMEOUT = Duration.ofSeconds(10);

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
    public boolean hasGuildAccess(long userId, long guildId) {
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

    @Override
    public boolean inSameVoiceChannel(long userId, long guildId) {
        GatewayDiscordClient client = Bot.getClient();
        if (client == null) return false;
        Snowflake gId = Snowflake.of(guildId);
        Optional<Snowflake> botChannel = botVoiceChannelId(gId);
        if (botChannel.isEmpty()) return false;
        Optional<Snowflake> userChannel = userVoiceChannelId(client, gId, Snowflake.of(userId));
        return userChannel.isPresent() && userChannel.get().equals(botChannel.get());
    }

    @Override
    public VoiceStatus voiceStatus(long userId, long guildId) {
        GatewayDiscordClient client = Bot.getClient();
        if (client == null) return VoiceStatus.NONE;
        Snowflake gId = Snowflake.of(guildId);
        Optional<Snowflake> userChannel = userVoiceChannelId(client, gId, Snowflake.of(userId));
        Optional<Snowflake> botChannel = botVoiceChannelId(gId);
        boolean same = userChannel.isPresent() && botChannel.isPresent() && userChannel.get().equals(botChannel.get());
        String userChannelName = userChannel.map(id -> channelName(client, id)).orElse(null);
        String botChannelName = same ? userChannelName : botChannel.map(id -> channelName(client, id)).orElse(null);
        return new VoiceStatus(userChannel.isPresent(), userChannelName, botChannel.isPresent(), botChannelName, same);
    }

    @Override
    public JoinResult joinUserVoiceChannel(long userId, long guildId) {
        GatewayDiscordClient client = Bot.getClient();
        if (client == null) return JoinResult.FAILED;
        Snowflake gId = Snowflake.of(guildId);
        Snowflake uId = Snowflake.of(userId);
        Optional<Snowflake> userChannelId = userVoiceChannelId(client, gId, uId);
        if (userChannelId.isEmpty()) return JoinResult.NOT_IN_VOICE;

        Optional<Snowflake> botChannelId = botVoiceChannelId(gId);
        if (botChannelId.isPresent() && botChannelId.get().equals(userChannelId.get())) {
            return JoinResult.JOINED;
        }

        try {
            AudioChannel channel = client.getChannelById(userChannelId.get())
                    .ofType(AudioChannel.class)
                    .block(TIMEOUT);
            if (channel == null) return JoinResult.FAILED;
            GuildAudioManager.of(gId).joinAndTrack(channel).block(JOIN_TIMEOUT);
            return JoinResult.JOINED;
        } catch (RuntimeException e) {
            log.warn("Failed to join voice channel {} in guild {} for user {}: {}",
                    userChannelId.get().asString(), gId.asString(), uId.asString(), e.getMessage());
            return JoinResult.FAILED;
        }
    }

    private Optional<Snowflake> userVoiceChannelId(GatewayDiscordClient client, Snowflake guildId, Snowflake userId) {
        // Read strictly from the gateway voice state cache (populated via GUILD_VOICE_STATES) to avoid REST 404s on every poll.
        return client.withRetrievalStrategy(EntityRetrievalStrategy.STORE)
                .getVoiceStateById(guildId, userId)
                .flatMap(vs -> Mono.justOrEmpty(vs.getChannelId()))
                .onErrorResume(e -> {
                    log.debug("Voice state lookup failed for {} in {}: {}", userId.asString(), guildId.asString(), e.toString());
                    return Mono.empty();
                })
                .blockOptional(TIMEOUT);
    }

    private Optional<Snowflake> botVoiceChannelId(Snowflake guildId) {
        if (!GuildAudioManager.hasConnection(guildId)) return Optional.empty();
        Optional<VoiceConnection> conn = GuildAudioManager.of(guildId).getConnection();
        if (conn.isEmpty()) return Optional.empty();
        return conn.get().getChannelId()
                .timeout(TIMEOUT)
                .onErrorResume(e -> Mono.empty())
                .blockOptional();
    }

    private String channelName(GatewayDiscordClient client, Snowflake channelId) {
        try {
            return client.getChannelById(channelId)
                    .ofType(AudioChannel.class)
                    .map(AudioChannel::getName)
                    .onErrorResume(e -> Mono.empty())
                    .block(TIMEOUT);
        } catch (RuntimeException e) {
            return null;
        }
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
                .filter(g -> hasGuildAccess(userId, g.getId().asLong()))
                .map(g -> new GuildInfo(
                        g.getId().asString(),
                        g.getName(),
                        g.getIconUrl(Image.Format.PNG).orElse(null),
                        GuildAudioManager.of(g.getId()).getConnection().isPresent()))
                .toList();
    }
}
