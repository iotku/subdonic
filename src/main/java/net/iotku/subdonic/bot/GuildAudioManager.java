package net.iotku.subdonic.bot;

import com.sedmelluq.discord.lavaplayer.player.AudioPlayer;
import com.sedmelluq.discord.lavaplayer.player.AudioPlayerManager;
import com.sedmelluq.discord.lavaplayer.player.DefaultAudioPlayerManager;
import com.sedmelluq.discord.lavaplayer.source.AudioSourceManagers;
import com.sedmelluq.discord.lavaplayer.track.playback.NonAllocatingAudioFrameBuffer;
import discord4j.common.util.Snowflake;
import discord4j.core.event.domain.VoiceStateUpdateEvent;
import discord4j.core.object.VoiceState;
import discord4j.core.object.entity.Guild;
import discord4j.core.object.entity.channel.*;
import discord4j.core.spec.AudioChannelJoinSpec;
import discord4j.core.spec.EmbedCreateSpec;
import discord4j.voice.VoiceConnection;
import net.iotku.subdonic.admin.UsageLog;
import net.iotku.subdonic.api.v1.dto.Song;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import reactor.core.Disposable;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.HashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.Collectors;

public class GuildAudioManager {
    public static final int DEFAULT_VOLUME = 45;
    // Volume is applied while decoding, so it only becomes audible once the already-buffered frames have played.
    // Lavaplayer's default buffer is 5s; keep it small so volume changes feel immediate.
    private static final int FRAME_BUFFER_MS = 1000;
    private static final AudioPlayerManager PLAYER_MANAGER;
    private final AudioPlayer player;
    private final AudioTrackScheduler scheduler;
    private final LavaPlayerAudioProvider provider;
    private volatile VoiceConnection voiceConnection; // null when not connected (cleared when the bot leaves)
    private final Snowflake guildId;
    private Snowflake lastTextChannel; // store last channel a command came from
    private Snowflake preferredTextChannel; // e.g. a bot-only channel
    private final HashMap<Integer, Song> lastSearchResults = new HashMap<>();
    private static final Logger log = LoggerFactory.getLogger(GuildAudioManager.class);

    static {
        PLAYER_MANAGER = new DefaultAudioPlayerManager();
        // This is an optimization strategy that Discord4J can utilize to minimize allocations
        PLAYER_MANAGER.getConfiguration().setFrameBufferFactory(NonAllocatingAudioFrameBuffer::new);
        PLAYER_MANAGER.setFrameBufferDuration(FRAME_BUFFER_MS);
        // Leave out lavaplayer's deprecated built-in YouTube source: YouTube is handled by YoutubeService (web panel only)
        AudioSourceManagers.registerRemoteSources(PLAYER_MANAGER,
                com.sedmelluq.discord.lavaplayer.source.youtube.YoutubeAudioSourceManager.class);
        AudioSourceManagers.registerLocalSource(PLAYER_MANAGER);
        PLAYER_MANAGER.getConfiguration()
                .setFrameBufferFactory(NonAllocatingAudioFrameBuffer::new);
    }

    private static final Map<Snowflake, GuildAudioManager> MANAGERS = new ConcurrentHashMap<>();

    public static GuildAudioManager of(Snowflake id) {
        return MANAGERS.computeIfAbsent(id, ignored -> new GuildAudioManager(id));
    }

    private GuildAudioManager(Snowflake guildId) {
        player = PLAYER_MANAGER.createPlayer();
        player.setVolume(DEFAULT_VOLUME);

        // Build scheduler
        scheduler = new AudioTrackScheduler(player);
        // Attach the scheduler to the player
        player.addListener(scheduler);
        // Attach the consumer that runs when playback starts
        scheduler.setOnTrackStart(track -> {
            // This code runs whenever a track starts playing
            Song song = (Song) track.getUserData(); // attached metadata
            UsageLog.log("bot", null, null, guildId.asLong(), "track-start", song.artist() + " - " + song.title());
            sendNowPlayingEmbed(song);
        });

        scheduler.setOnTrackAdd(track -> {
            Song song = (Song) track.getUserData(); // attached metadata
            getPreferredTextChannel().flatMap(ch -> ch.createMessage("Added: " + song.artist() + " - " + song.title()))
                    .subscribe();
        });

        provider = new LavaPlayerAudioProvider(player);

        this.guildId = guildId;
    }

    /**
     * Send a nowPlaying enbed to the most preferred text channel
     * @param track a Song with the metadata to be sent in the embed message
     * @return a EmbedCreateSpec, we mostly just care about the side effect of sending the message
     */
    public EmbedCreateSpec sendNowPlayingEmbed(Song track) {
        String query = track.title() + " " + track.artist();
        String encodedQuery = URLEncoder.encode(query, StandardCharsets.UTF_8);
        String youtubeSearchUrl = "https://www.youtube.com/results?search_query=" + encodedQuery;

        String encodedArtist = URLEncoder.encode(track.artist(), StandardCharsets.UTF_8);
        String youtubeArtistUrl = "https://www.youtube.com/results?search_query=" + encodedArtist;


        EmbedCreateSpec embed = EmbedCreateSpec.builder()
                .title(track.title())
                .url(youtubeSearchUrl)
                .author(track.artist(), youtubeArtistUrl, "https://i.imgur.com/9JhMjVX.png")
//                .description("a description")
//                .thumbnail("https://i.imgur.com/F9BhEoz.png")
//                .image("https://i.imgur.com/F9BhEoz.png")
                .timestamp(Instant.now())
                .footer(getScheduler().getQueue().size() + " Tracks Queued.", "https://i.imgur.com/9JhMjVX.png")
                .build();

        getPreferredTextChannel()
                .flatMap(channel -> channel.createMessage(embed))
                .subscribe();
        return embed;
    }

    /**
     * Return the channel the message should most likely be sent to for good UX.
     * Send to preferredTextChannel -> lastTextChannel -> first TextChannel in Guild
     * @return a {@code Mono} that completes with the preferred MessageChannel
     */
    public Mono<MessageChannel> getPreferredTextChannel() {
        Snowflake fallbackId = preferredTextChannel != null ? preferredTextChannel : lastTextChannel;
        if (fallbackId != null) {
            return Bot.getClient().getChannelById(fallbackId).ofType(MessageChannel.class);
        }

        // fallback to first text channel in guild
        return Bot.getClient().getGuildById(guildId)
                .flatMapMany(Guild::getChannels)
                .ofType(TextChannel.class)
                .next()
                .cast(MessageChannel.class);
    }

    /**
     * Track the last channel that a text message was sent to.
     * @param lastTextChannel the last place the bot received a textMessage
     */
    public void setLastTextChannel(Snowflake lastTextChannel) {
        this.lastTextChannel = lastTextChannel;
    }


    private Mono<Boolean> isAlone(AudioChannel channel) {
        return channel.getVoiceStates()
                .count()
                .map(count -> count == 1L);
    }

    /**
     * Join a AudioChannel and keep track of membership, e.g. disconnect when empty.
     * @param channel a AudioChannel to join and keep track membership
     * @return a {@code Mono} that completes with the active {@link VoiceConnection}
     *         once the bot has joined
     */
    public Mono<VoiceConnection> joinAndTrack(AudioChannel channel) {
        return channel.join(
                        AudioChannelJoinSpec.builder()
                                .provider(getProvider())
                                .selfDeaf(true)
                                .build()
                )
                .doOnNext(this::setConnection)
                .flatMap(conn -> {
                    AtomicReference<Disposable> listenerRef = new AtomicReference<>();
                    AtomicReference<Disposable> pendingDisconnect = new AtomicReference<>();

                    Disposable listener = channel.getClient().getEventDispatcher()
                            .on(VoiceStateUpdateEvent.class)
                            .filter(vue -> {
                                var oldChannel = vue.getOld().flatMap(VoiceState::getChannelId);
                                var newChannel = vue.getCurrent().getChannelId();
                                // Only consider events where the user changed channels
                                return !Objects.equals(oldChannel.orElse(null), newChannel.orElse(null))
                                        && (oldChannel.map(channel.getId()::equals).orElse(false)
                                        || newChannel.map(channel.getId()::equals).orElse(false));
                            })
                            .flatMap(vue -> {
                                // Bot left the channel
                                if (vue.getCurrent().getUserId().equals(Bot.getClient().getSelfId())
                                        && !vue.getCurrent().getChannelId().map(channel.getId()::equals).orElse(false)) {
                                    // Dispose any pending timer
                                    Disposable timer = pendingDisconnect.getAndSet(null);
                                    if (timer != null && !timer.isDisposed()) timer.dispose();

                                    // Dispose the listener itself
                                    Disposable l = listenerRef.getAndSet(null);
                                    if (l != null && !l.isDisposed()) l.dispose();

                                    // Forget the connection, unless a newer one already replaced it
                                    if (voiceConnection == conn) voiceConnection = null;

                                    log.info("Bot left channel, cleaned up listener and timers");
                                    return Mono.empty();
                                }
                                return isAlone(channel);
                            })
                            .subscribe(alone -> {
                                if (alone) {
                                    if (pendingDisconnect.get() == null || pendingDisconnect.get().isDisposed()) {
                                        log.info("Channel empty, disconnecting in 10s");
                                        Disposable timer = Mono.delay(Duration.ofSeconds(10))
                                                .flatMap(t -> isAlone(channel))
                                                .filter(Boolean::booleanValue)
                                                .flatMap(t -> conn.disconnect())
                                                .subscribe();
                                        pendingDisconnect.set(timer);
                                    }
                                } else {
                                    Disposable timer = pendingDisconnect.getAndSet(null);
                                    if (timer != null && !timer.isDisposed()) timer.dispose();
                                    log.info("Channel refilled, disposing timer");
                                }
                            });

                    listenerRef.set(listener); // store it so we can dispose inside lambda

                    return Mono.just(conn);
                });
    }

    /**
     * Leave the voice channel, if connected: tell Discord the bot left (so it doesn't linger in the channel), then
     * close the voice connection.
     * <p>
     * The leave is only queued for the gateway, so callers about to log out must wait for Discord to confirm it
     * (see {@code Bot#shutdown}); logging out straight away can drop it.
     * @return a {@code Mono} that completes once the leave is queued and the voice connection closed
     */
    public Mono<Void> disconnect() {
        VoiceConnection conn = voiceConnection;
        voiceConnection = null;
        if (conn == null) return Mono.empty();

        Mono<Void> leave = conn.getChannelId()
                .flatMap(channelId -> Bot.getClient().getChannelById(channelId))
                .ofType(AudioChannel.class)
                .flatMap(AudioChannel::sendDisconnectVoiceState)
                .onErrorResume(e -> {
                    log.warn("Failed to send voice leave in guild {}: {}", guildId.asString(), e.getMessage());
                    return Mono.empty();
                });
        return leave.then(conn.disconnect());
    }

    /**
     * Leave every voice channel the bot is connected to, e.g. before shutting down.
     * @return a {@code Mono} that completes once every guild has been disconnected (failures are logged, not thrown)
     */
    public static Mono<Void> disconnectAll() {
        return Flux.fromIterable(MANAGERS.values())
                .flatMap(manager -> manager.disconnect()
                        .onErrorResume(e -> {
                            log.warn("Failed to disconnect from voice in guild {}: {}", manager.guildId.asString(), e.getMessage());
                            return Mono.empty();
                        }))
                .then();
    }

    /**
     * @return the ids of guilds this process holds a voice connection in
     */
    public static Set<Snowflake> connectedGuildIds() {
        return MANAGERS.values().stream()
                .filter(manager -> manager.voiceConnection != null)
                .map(manager -> manager.guildId)
                .collect(Collectors.toUnmodifiableSet());
    }

    /**
     * Whether this process holds a voice connection for the guild. Discord may still show the bot in a channel
     * without one, e.g. left over from before a restart.
     */
    public static boolean hasConnection(Snowflake guildId) {
        GuildAudioManager manager = MANAGERS.get(guildId);
        return manager != null && manager.voiceConnection != null;
    }

    // getters
    public AudioPlayer getPlayer() {
        return player;
    }
    public LavaPlayerAudioProvider getProvider() {
        return provider;
    }
    public static AudioPlayerManager getPlayerManager() {
        return PLAYER_MANAGER;
    }

    public AudioTrackScheduler getScheduler() {
        return scheduler;
    }

    public Optional<VoiceConnection> getConnection() {
        return Optional.ofNullable(this.voiceConnection);
    }

    public HashMap<Integer, Song> getLastSearchResults() {
        return lastSearchResults;
    }

    // Setters
    public void setConnection(VoiceConnection connection) {
        this.voiceConnection = connection;
    }

}