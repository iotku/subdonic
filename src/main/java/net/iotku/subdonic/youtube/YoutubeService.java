package net.iotku.subdonic.youtube;

import com.sedmelluq.discord.lavaplayer.tools.FriendlyException;
import com.sedmelluq.discord.lavaplayer.track.AudioItem;
import com.sedmelluq.discord.lavaplayer.track.AudioPlaylist;
import com.sedmelluq.discord.lavaplayer.track.AudioReference;
import com.sedmelluq.discord.lavaplayer.track.AudioTrack;
import com.sedmelluq.discord.lavaplayer.track.AudioTrackInfo;
import dev.lavalink.youtube.YoutubeAudioSourceManager;
import dev.lavalink.youtube.YoutubeSourceOptions;
import dev.lavalink.youtube.clients.Tv;
import dev.lavalink.youtube.clients.Web;
import dev.lavalink.youtube.clients.skeleton.Client;
import discord4j.common.util.Snowflake;
import jakarta.annotation.PreDestroy;
import net.iotku.subdonic.ApiClient.Http;
import net.iotku.subdonic.api.v1.dto.Song;
import net.iotku.subdonic.bot.AudioTrackScheduler;
import net.iotku.subdonic.bot.GuildAudioManager;
import net.iotku.subdonic.subsonic.SubsonicService;
import net.iotku.subdonic.web.SongCatalog;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.io.InputStream;
import java.net.http.HttpResponse;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * YouTube search, loading and thumbnails for the web panel. Discord commands never reach this: they only build
 * Subsonic songs. The source manager is used directly (never through the shared player manager's loadItem), so
 * only strings built here (a {@code ytsearch:} query or a canonical watch URL) are ever resolved.
 */
@Service
@EnableConfigurationProperties(YoutubeProperties.class)
public class YoutubeService {
    private static final Logger log = LoggerFactory.getLogger(YoutubeService.class);
    public static final int MAX_RESULTS = 15;
    private static final int THUMB_MAX_BYTES = 2 * 1024 * 1024;

    private final boolean enabled;
    private final long maxLengthMs; // 0 = no limit
    private final SongCatalog catalog;
    private final YoutubeAudioSourceManager source;
    private final ExecutorService loader;

    public YoutubeService(YoutubeProperties props, SongCatalog catalog) {
        this.enabled = props.enabled();
        this.maxLengthMs = props.maxLengthMinutes() * 60_000L;
        this.catalog = catalog;
        if (!enabled) {
            this.source = null;
            this.loader = null;
            return;
        }
        List<Client> clients = new ArrayList<>(Arrays.asList(YoutubeAudioSourceManager.DEFAULT_CLIENTS));
        if (props.oauthRefreshToken() != null) clients.add(new Tv()); // the TV client is the one that can use OAuth
        YoutubeSourceOptions opts = new YoutubeSourceOptions()
                .setAllowSearch(true).setAllowDirectVideoIds(false).setAllowDirectPlaylistIds(false);
        this.source = new YoutubeAudioSourceManager(opts, clients.toArray(Client[]::new));
        if (props.oauthRefreshToken() != null) source.useOauth2(props.oauthRefreshToken(), true);
        if (props.poToken() != null && props.visitorData() != null) {
            Web.setPoTokenAndVisitorData(props.poToken(), props.visitorData());
        }
        this.loader = Executors.newFixedThreadPool(2, r -> {
            Thread t = new Thread(r, "youtube-loader");
            t.setDaemon(true);
            return t;
        });
        log.info("YouTube enabled for the web panel (oauth={}, poToken={}, maxLength={})",
                props.oauthRefreshToken() != null, props.poToken() != null,
                maxLengthMs == 0 ? "unlimited" : props.maxLengthMinutes() + "min");
    }

    public boolean enabled() {
        return enabled;
    }

    /** Longest video that can be queued, in minutes; 0 means no limit. */
    public int maxLengthMinutes() {
        return (int) (maxLengthMs / 60_000);
    }

    /** Thrown when a pasted link is a video over the length limit. */
    public static class TooLongException extends RuntimeException {
        public TooLongException(String message) { super(message); }
    }

    /** Whether a video of this length (ms; unknown if <= 0 or Long.MAX_VALUE) may be queued. */
    boolean allowedLength(long lengthMs) {
        if (maxLengthMs == 0) return true;
        return lengthMs > 0 && lengthMs != Long.MAX_VALUE && lengthMs <= maxLengthMs; // unknown lengths are refused
    }

    /**
     * Search YouTube, or resolve a single video when given a YouTube link. Results are remembered in the catalog so
     * they can be queued by id. Live streams and videos over the length limit are left out.
     * @throws IllegalArgumentException if the input is a link but not a single YouTube video
     * @throws TooLongException if the input is a link to a video over the length limit
     */
    public List<Song> search(String query) {
        requireEnabled();
        Optional<String> id = YoutubeUrls.videoId(query);
        if (id.isEmpty() && YoutubeUrls.looksLikeUrl(query)) throw new IllegalArgumentException("Not a YouTube video link");
        AudioItem item = resolve(id.map(YoutubeUrls::watchUrl).orElse(YoutubeAudioSourceManager.SEARCH_PREFIX + query));
        List<AudioTrack> tracks = switch (item) {
            case AudioTrack t -> List.of(t);
            case AudioPlaylist p -> p.getTracks();
            case null, default -> List.of();
        };
        if (id.isPresent() && tracks.size() == 1 && !allowedLength(tracks.getFirst().getInfo().length)) {
            throw new TooLongException("Videos longer than " + maxLengthMinutes() + " minutes can't be queued");
        }
        List<Song> songs = tracks.stream()
                .map(AudioTrack::getInfo)
                .filter(i -> !i.isStream && YoutubeUrls.isVideoId(i.identifier) && allowedLength(i.length))
                .limit(MAX_RESULTS)
                .map(YoutubeService::toSong)
                .toList();
        catalog.remember(songs);
        return songs;
    }

    static Song toSong(AudioTrackInfo i) {
        Integer seconds = i.length > 0 && i.length != Long.MAX_VALUE ? (int) (i.length / 1000) : null;
        return new Song(i.title, i.author, "YouTube", null, i.identifier, seconds, i.identifier, Song.Source.YOUTUBE);
    }

    /** Load a previously returned video and queue it in the guild. Asynchronous; failures are only logged. */
    public void enqueue(Song song, Snowflake guildId) {
        requireEnabled();
        if (!song.isYoutube() || !YoutubeUrls.isVideoId(song.id())) throw new IllegalArgumentException("Not a YouTube song");
        loader.execute(() -> {
            try {
                if (resolve(YoutubeUrls.watchUrl(song.id())) instanceof AudioTrack track) {
                    if (!allowedLength(track.getDuration())) { // re-checked on the track that will actually play
                        log.warn("YouTube video {} is over the length limit, not queued", song.id());
                        return;
                    }
                    AudioTrackScheduler.queueLoaded(track, song, guildId);
                } else {
                    log.warn("YouTube video {} could not be loaded", song.id());
                }
            } catch (RuntimeException e) {
                log.error("Loading YouTube video {} failed: {}", song.id(), e.getMessage());
            }
        });
    }

    /**
     * Thumbnail of a video the server has returned in a search, from YouTube's fixed image host. Sniffed and
     * size-capped like Subsonic art. Web panel only: never sent to Discord.
     */
    public Optional<SubsonicService.CoverArt> thumbnail(String videoId) {
        if (!enabled || !YoutubeUrls.isVideoId(videoId) || catalog.find(Song.Source.YOUTUBE, videoId).isEmpty()) {
            return Optional.empty();
        }
        try {
            HttpResponse<InputStream> resp = Http.makeGetRequestStream("https://i.ytimg.com/vi/" + videoId + "/mqdefault.jpg");
            try (InputStream in = resp.body()) {
                if (resp.statusCode() != 200) return Optional.empty();
                byte[] data = in.readNBytes(THUMB_MAX_BYTES + 1);
                if (data.length > THUMB_MAX_BYTES) return Optional.empty();
                String type = SubsonicService.sniffImageType(data);
                return type == null ? Optional.empty() : Optional.of(new SubsonicService.CoverArt(data, type));
            }
        } catch (IOException | RuntimeException e) {
            log.debug("YouTube thumbnail fetch failed: {}", e.getMessage());
            return Optional.empty();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return Optional.empty();
        }
    }

    private AudioItem resolve(String identifier) {
        try {
            return source.loadItem(GuildAudioManager.getPlayerManager(), new AudioReference(identifier, null));
        } catch (FriendlyException e) {
            log.warn("YouTube lookup failed: {}", e.getMessage());
            return null;
        }
    }

    private void requireEnabled() {
        if (!enabled) throw new IllegalStateException("YouTube is disabled");
    }

    @PreDestroy
    void shutdown() {
        if (loader != null) loader.shutdownNow();
        if (source != null) source.shutdown();
    }
}
