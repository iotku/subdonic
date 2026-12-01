package net.iotku.subdonic.bot;

import discord4j.common.util.Snowflake;
import discord4j.core.DiscordClient;
import discord4j.core.GatewayDiscordClient;
import discord4j.core.event.domain.VoiceStateUpdateEvent;
import discord4j.core.event.domain.guild.GuildCreateEvent;
import discord4j.core.event.domain.guild.GuildDeleteEvent;
import discord4j.core.event.domain.lifecycle.ReadyEvent;
import discord4j.core.event.domain.message.MessageCreateEvent;
import discord4j.core.object.VoiceState;
import discord4j.discordjson.json.ApplicationInfoData;
import discord4j.discordjson.possible.Possible;
import discord4j.gateway.intent.Intent;
import discord4j.gateway.intent.IntentSet;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.ContextClosedEvent;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;
import reactor.core.publisher.Mono;

import java.io.IOException;
import java.time.Duration;
import java.util.Arrays;
import java.util.Set;

import net.iotku.subdonic.ApiClient.Search;
import net.iotku.subdonic.admin.AbuseControls;
import net.iotku.subdonic.admin.UsageLog;
import net.iotku.subdonic.ApiClient.Stream;
import net.iotku.subdonic.api.v1.dto.DiscordGuild;
import net.iotku.subdonic.status.GuildRegistry;
import net.iotku.subdonic.subsonic.SubsonicService;


@Component
@SuppressWarnings("unused") // SpringBoot loads this via the @Component annotation
public class Bot {
    private static final int MAX_RETRY = 5; // Most times we should attempt to repeat a network action
    private static final Duration SHUTDOWN_TIMEOUT = Duration.ofSeconds(8); // within docker stop's 10s grace period
    private static final Duration LEAVE_CONFIRM_TIMEOUT = Duration.ofSeconds(4);
    private static final Logger logger = LoggerFactory.getLogger(Bot.class);
    private final Commands commands;

    private static volatile GatewayDiscordClient client;
    private Long ownerId; // The owner of the bot according to Discord
    private final String DISCORD_TOKEN;
    private final SubsonicService subsonic;
    private final GuildRegistry guildRegistry;

    public Bot(@Value("${discord.token}") String token, SubsonicService subsonic, GuildRegistry guildRegistry) {
        this.commands = new Commands(this);
        this.DISCORD_TOKEN = token;
        this.subsonic = subsonic;
        this.guildRegistry = guildRegistry;
        // Subsonic is only reached in-process, never over our web API, so its endpoints/credentials stay private
        Search.init(subsonic);
        Stream.init(subsonic);
    }

    // NOTE: We use this EventListener so the rest of the application is fully started before the bot logs in
    @EventListener(ApplicationReadyEvent.class)
    private void init() {
        if (DISCORD_TOKEN == null) { // This should only be null when testing
            System.err.println("DISCORD_TOKEN was null: (!) NOT STARTING BOT (!), hopefully we're running tests...");
            return;
        }

        subsonic.testConnection(); // logs whether the Subsonic server is reachable

        // NOTE: Must have "Message Content Intent" enabled in developer dev portal bot settings
        client = DiscordClient.create(DISCORD_TOKEN)
                .gateway()
                .setEnabledIntents(IntentSet.nonPrivileged().or(IntentSet.of(Intent.MESSAGE_CONTENT)))
                .login()
                .block();
        assert client != null;
        handleEvents();
        fetchOwnerId();
    }

    private void handleEvents() {
        client.on(ReadyEvent.class).subscribe(event -> logger.info("Discord client is ready"));

        client.on(GuildCreateEvent.class).subscribe(event -> {
            logger.info("In guild: {} | {}", event.getGuild().getId().asString(), event.getGuild().getName());
            guildRegistry.upsert(DiscordGuild.fromNativeGuild(event.getGuild()));
            leaveStaleVoiceChannel(event);
        });

        client.on(GuildDeleteEvent.class).subscribe(event -> {
            if (event.isUnavailable()) { // Discord outage, not a removal; GUILD_CREATE follows when it recovers
                logger.info("Guild unavailable: {}", event.getGuildId().asString());
                return;
            }
            logger.info("Removed from guild: {}", event.getGuildId().asString());
            guildRegistry.remove(event.getGuildId().asString());
        });

        // React to command chat messages
        // NOTE: Each command runs in its own error boundary. An error escaping into this flatMap would terminate
        //       the MessageCreateEvent subscription, and the bot would silently stop responding to all commands.
        client.getEventDispatcher().on(MessageCreateEvent.class)
                .flatMap(event -> Mono.defer(() -> handleCommand(event))
                        .onErrorResume(e -> {
                            logger.error("Command failed for message: {}", event.getMessage().getContent(), e);
                            return Mono.empty();
                        }))
                .subscribe();
    }

    /**
     * If Discord still shows the bot in a voice channel this process never joined (e.g. left over from before a
     * restart or crash), leave it. Otherwise the bot lingers there, silent, until Discord times it out.
     */
    private void leaveStaleVoiceChannel(GuildCreateEvent event) {
        Snowflake guildId = event.getGuild().getId();
        if (GuildAudioManager.hasConnection(guildId)) return; // a live connection of ours, not stale

        Snowflake selfId = event.getClient().getSelfId();
        event.getGuild().getVoiceStates()
                .filter(state -> state.getUserId().equals(selfId))
                .next()
                .flatMap(VoiceState::getChannel)
                .flatMap(channel -> {
                    logger.info("Leaving stale voice channel {} in guild {}", channel.getId().asString(), guildId.asString());
                    return channel.sendDisconnectVoiceState();
                })
                .subscribe(null, e -> logger.warn("Failed to leave stale voice channel in guild {}: {}",
                        guildId.asString(), e.getMessage()));
    }

    /**
     * Leave voice channels and log out on a planned shutdown (e.g. SIGTERM from {@code docker stop}). Without an
     * explicit disconnect Discord keeps showing the bot in the channel until it times out.
     */
    @EventListener(ContextClosedEvent.class)
    private void shutdown() {
        if (client == null) return;

        Set<Snowflake> connectedGuilds = GuildAudioManager.connectedGuildIds();
        logger.info("Shutting down: leaving {} voice channel(s) and logging out of Discord", connectedGuilds.size());

        // Voice leaves are only queued for the gateway, and logout() closes it without draining that queue, so a
        // leave can be dropped (audio stops, but Discord keeps showing the bot in the channel). Wait for Discord to
        // confirm each leave before logging out.
        Snowflake selfId = client.getSelfId();
        Mono<Void> leavesConfirmed = connectedGuilds.isEmpty() ? Mono.empty() : client.on(VoiceStateUpdateEvent.class)
                .map(VoiceStateUpdateEvent::getCurrent)
                .filter(state -> state.getUserId().equals(selfId) && state.getChannelId().isEmpty())
                .map(VoiceState::getGuildId)
                .filter(connectedGuilds::contains)
                .distinct()
                .take(connectedGuilds.size())
                .then()
                .timeout(LEAVE_CONFIRM_TIMEOUT, Mono.fromRunnable(() ->
                        logger.warn("Discord didn't confirm every voice leave within {}s", LEAVE_CONFIRM_TIMEOUT.toSeconds())));

        // Mono.when subscribes in order, so we're listening for confirmations before the leaves are sent
        Mono.when(leavesConfirmed, GuildAudioManager.disconnectAll())
                .then(client.logout())
                .timeout(SHUTDOWN_TIMEOUT)
                .onErrorResume(e -> {
                    logger.warn("Clean Discord shutdown failed: {}", e.toString());
                    return Mono.empty();
                })
                .block();
        client = null;
    }

    private Mono<Void> handleCommand(MessageCreateEvent event) {
        if (!commands.isCommand(event)) return Mono.empty(); // exit early

        // args[0] is the command
        String[] args = commands.stripCommandPrefixOrMentions(event).trim().split("\\s+");
        if (args.length == 0) return Mono.empty();

        Command command = Commands.get(args[0].toLowerCase());
        if (command == null) return Mono.empty(); // TODO: Maybe add some user feedback that the command was not found

        String[] cmdArgs = Arrays.copyOfRange(args, 1, args.length);
        if (!allowCommand(event, args[0].toLowerCase(), cmdArgs)) return Mono.empty();
        logger.info("Attempting to run command: {}", Arrays.toString(args));
        try {
            return command.execute(event, cmdArgs);
        } catch (IOException e) {
            return Mono.error(e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return Mono.error(e);
        }
    }

    /** Bans, rate limits and usage logging for chat commands. @return false if the command must be ignored */
    private boolean allowCommand(MessageCreateEvent event, String command, String[] args) {
        Long userId = event.getMessage().getAuthor().map(u -> u.getId().asLong()).orElse(null);
        String userName = event.getMessage().getAuthor().map(discord4j.core.object.entity.User::getUsername).orElse(null);
        Long guildId = event.getGuildId().map(Snowflake::asLong).orElse(null);
        AbuseControls abuse = AbuseControls.instance();
        if (abuse == null || userId == null) return true;

        boolean admin = ownerId != null && ownerId.equals(userId);
        switch (abuse.check(userId, guildId, AbuseControls.Category.CHAT, admin)) {
            case BANNED -> {
                UsageLog.log("chat", userId, userName, guildId, "banned", command);
                return false;
            }
            case RATE_LIMITED -> {
                UsageLog.log("chat", userId, userName, guildId, "rate-limited", command);
                return false;
            }
            case OK -> { }
        }
        UsageLog.log("chat", userId, userName, guildId, command, String.join(" ", args));
        return true;
    }

    private void fetchOwnerId() {
        for (int attempt = 0; attempt < MAX_RETRY; attempt++) {
            this.ownerId = client.rest().getApplicationInfo()
                    .map(ApplicationInfoData::owner)
                    .map(Possible::toOptional)
                    .flatMap(Mono::justOrEmpty)
                    .map(user -> Snowflake.asLong(user.id()))
                    .timeout(Duration.ofSeconds(10))
                    .doOnError(e -> logger.info("Failed to fetch owner ID: {}", e.getMessage()))
                    .block();
            if (this.ownerId != null && this.ownerId != 0) break;
        }

        if (this.ownerId == null || this.ownerId == 0) {
            throw new RuntimeException("Could not determine ownerId");
        }

        logger.info("OwnerId set to: {}", ownerId);
    }

    public Long getOwnerId() {
        return this.ownerId;
    }

    public static GatewayDiscordClient getClient() {
        return client;
    }
}