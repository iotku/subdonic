package net.iotku.subdonic.web;

import discord4j.common.util.Snowflake;
import net.iotku.subdonic.ApiClient.Search;
import net.iotku.subdonic.admin.AbuseControls;
import net.iotku.subdonic.admin.UsageLog;
import net.iotku.subdonic.api.v1.dto.Song;
import net.iotku.subdonic.bot.GuildAudioManager;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import net.iotku.subdonic.subsonic.SubsonicService;
import net.iotku.subdonic.youtube.YoutubeService;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.core.user.OAuth2User;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

import java.time.Duration;
import java.util.List;

@RestController
@RequestMapping("/web/api")
public class WebApiController {
    private static final Logger log = LoggerFactory.getLogger(WebApiController.class);

    /** @param youtubeMaxMinutes longest YouTube video that can be queued; 0 = no limit */
    public record Me(String id, String name, boolean botAdmin, boolean youtube, int youtubeMaxMinutes) {}
    public record SeekRequest(long positionMs) {}
    public record VolumeRequest(int volume) {}

    public record MoveRequest(int index) {}
    /** @param source "subsonic" (default) or "youtube" */
    public record AddRequest(String songId, String source) {}

    private static final int MAX_QUERY = 100;
    private static final int MAX_YOUTUBE_QUERY = 200; // links are longer than search terms
    private static final int MAX_RESULTS = 30;

    private final GuildAccess access;
    private final PlayerService players;
    private final SongCatalog catalog;
    private final AbuseControls abuse;
    private final SubsonicService subsonic;
    private final YoutubeService youtube;

    public WebApiController(GuildAccess access, PlayerService players, SongCatalog catalog, AbuseControls abuse,
                            SubsonicService subsonic, YoutubeService youtube) {
        this.subsonic = subsonic;
        this.youtube = youtube;
        this.access = access;
        this.players = players;
        this.catalog = catalog;
        this.abuse = abuse;
    }

    private static String nameOf(OAuth2User user) {
        String n = user.getAttribute("global_name");
        return n != null ? n : user.getAttribute("username");
    }

    private static long userId(OAuth2User user) {
        return Long.parseLong(user.getName());
    }

    private GuildAudioManager authorizeControl(OAuth2User user, long guildId, String action) {
        return authorizeControl(user, guildId, action, null, AbuseControls.Category.ACTION);
    }

    /** Ban + rate limit + guild access (admin or bot role) + same voice channel checks for playback/queue control. */
    private GuildAudioManager authorizeControl(OAuth2User user, long guildId, String action, String detail, AbuseControls.Category cat) {
        return authorize(user, guildId, action, detail, cat, true);
    }

    /** Ban + rate limit + guild access (admin or bot role) without requiring the user to already be in the bot's voice channel. */
    private GuildAudioManager authorizeGuild(OAuth2User user, long guildId, String action, String detail, AbuseControls.Category cat) {
        return authorize(user, guildId, action, detail, cat, false);
    }

    private GuildAudioManager authorize(OAuth2User user, long guildId, String action, String detail,
                                        AbuseControls.Category cat, boolean requireSameVoice) {
        long uid = userId(user);
        boolean admin = access.isBotAdmin(uid);
        switch (abuse.check(uid, guildId, cat, admin)) {
            case BANNED -> {
                UsageLog.log("web", uid, nameOf(user), guildId, "banned", action);
                throw new ResponseStatusException(HttpStatus.FORBIDDEN, "You (or this server) are banned from using this bot");
            }
            case RATE_LIMITED -> {
                UsageLog.log("web", uid, nameOf(user), guildId, "rate-limited", action);
                throw new ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS, "Slow down");
            }
            case OK -> { }
        }
        if (!access.hasGuildAccess(uid, guildId)) {
            log.warn("web: DENIED user={} guild={} action={}", user.getName(), guildId, action);
            UsageLog.log("web", uid, nameOf(user), guildId, "denied", action);
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "No access to this guild");
        }
        if (requireSameVoice && !access.inSameVoiceChannel(uid, guildId)) {
            log.warn("web: DENIED (not in same voice channel) user={} guild={} action={}", user.getName(), guildId, action);
            UsageLog.log("web", uid, nameOf(user), guildId, "denied", action + " (not in voice)");
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "You must be in the same voice channel as the bot");
        }
        if (cat == AbuseControls.Category.VOLUME) return GuildAudioManager.of(Snowflake.of(guildId)); // slider drags: don't spam the log
        log.info("web: user={} guild={} action={}", user.getName(), guildId, action);
        UsageLog.log("web", uid, nameOf(user), guildId, action, detail);
        return GuildAudioManager.of(Snowflake.of(guildId));
    }

    /** Read-only access check (polling): bans and guild access apply, rate limits and logging do not. */
    private GuildAudioManager authorizeRead(OAuth2User user, long guildId) {
        long uid = userId(user);
        boolean admin = access.isBotAdmin(uid);
        if (abuse.isBanned(uid, guildId, admin) || !access.hasGuildAccess(uid, guildId)) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN);
        }
        return GuildAudioManager.of(Snowflake.of(guildId));
    }

    private PlayerService.PlayerState playerState(OAuth2User user, long guildId, GuildAudioManager m) {
        return players.state(m, access.voiceStatus(userId(user), guildId));
    }

    @GetMapping("/me")
    public Me me(@AuthenticationPrincipal OAuth2User user) {
        return new Me(user.getName(), nameOf(user), access.isBotAdmin(userId(user)), youtube.enabled(),
                youtube.enabled() ? youtube.maxLengthMinutes() : 0);
    }

    /**
     * Album art for a song the bot has returned, proxied so Subsonic credentials never reach the browser. Only
     * verified raster images are served. Web panel only: art is deliberately never sent to Discord.
     */
    @GetMapping("/art/{id:[A-Za-z0-9._-]{1,100}}")
    public ResponseEntity<byte[]> art(@AuthenticationPrincipal OAuth2User user, @PathVariable String id) {
        long uid = userId(user);
        if (abuse.isBanned(uid, null, access.isBotAdmin(uid))) throw new ResponseStatusException(HttpStatus.FORBIDDEN);
        return image(subsonic.coverArt(id));
    }

    /** Thumbnail of a YouTube video the bot has returned in a search, proxied like album art. Web panel only. */
    @GetMapping("/yt-art/{id:[A-Za-z0-9_-]{11}}")
    public ResponseEntity<byte[]> youtubeArt(@AuthenticationPrincipal OAuth2User user, @PathVariable String id) {
        long uid = userId(user);
        if (abuse.isBanned(uid, null, access.isBotAdmin(uid))) throw new ResponseStatusException(HttpStatus.FORBIDDEN);
        return image(youtube.thumbnail(id));
    }

    private static ResponseEntity<byte[]> image(java.util.Optional<SubsonicService.CoverArt> img) {
        return img.map(art -> ResponseEntity.ok()
                        .contentType(MediaType.parseMediaType(art.contentType()))
                        .cacheControl(CacheControl.maxAge(Duration.ofDays(1)).cachePrivate())
                        .header("Content-Security-Policy", "default-src 'none'; sandbox")
                        .body(art.data()))
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND));
    }

    @GetMapping("/guilds")
    public List<GuildAccess.GuildInfo> guilds(@AuthenticationPrincipal OAuth2User user) {
        long uid = userId(user);
        if (abuse.isBanned(uid, null, access.isBotAdmin(uid))) return List.of();
        return access.accessibleGuilds(uid).stream()
                .filter(g -> access.isBotAdmin(uid) || !abuse.isGuildBanned(Long.parseLong(g.id())))
                .toList();
    }

    @GetMapping("/guilds/{guildId}/player")
    public PlayerService.PlayerState state(@AuthenticationPrincipal OAuth2User user, @PathVariable long guildId) {
        return playerState(user, guildId, authorizeRead(user, guildId));
    }

    /** Join the bot to the requesting user's voice channel in this guild (requires admin or designated bot role). */
    @PostMapping("/guilds/{guildId}/player/join")
    public PlayerService.PlayerState join(@AuthenticationPrincipal OAuth2User user, @PathVariable long guildId) {
        GuildAudioManager m = authorizeGuild(user, guildId, "join", null, AbuseControls.Category.ACTION);
        GuildAccess.JoinResult result = access.joinUserVoiceChannel(userId(user), guildId);
        if (result == GuildAccess.JoinResult.NOT_IN_VOICE) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "You must be in a voice channel in this server");
        }
        if (result != GuildAccess.JoinResult.JOINED) {
            throw new ResponseStatusException(HttpStatus.BAD_GATEWAY, "Could not join your voice channel");
        }
        return playerState(user, guildId, m);
    }

    @PostMapping("/guilds/{guildId}/player/{action:pause|resume|clear|next|previous}")
    public PlayerService.PlayerState control(@AuthenticationPrincipal OAuth2User user, @PathVariable long guildId,
                                             @PathVariable String action) {
        GuildAudioManager m = authorizeControl(user, guildId, action);
        switch (action) {
            case "pause" -> players.pause(m);
            case "resume" -> players.resume(m);
            case "clear" -> players.clear(m);
            case "next" -> players.next(m);
            case "previous" -> players.previous(m);
            default -> throw new ResponseStatusException(HttpStatus.BAD_REQUEST);
        }
        return playerState(user, guildId, m);
    }

    @PostMapping("/guilds/{guildId}/player/seek")
    public PlayerService.PlayerState seek(@AuthenticationPrincipal OAuth2User user, @PathVariable long guildId,
                                          @RequestBody SeekRequest req) {
        GuildAudioManager m = authorizeControl(user, guildId, "seek");
        if (!players.seek(m, req.positionMs())) throw new ResponseStatusException(HttpStatus.CONFLICT, "Nothing seekable is playing");
        return playerState(user, guildId, m);
    }

    @PostMapping("/guilds/{guildId}/player/volume")
    public PlayerService.PlayerState volume(@AuthenticationPrincipal OAuth2User user, @PathVariable long guildId,
                                            @RequestBody VolumeRequest req) {
        GuildAudioManager m = authorizeControl(user, guildId, "volume", null, AbuseControls.Category.VOLUME);
        players.volume(m, req.volume());
        return playerState(user, guildId, m);
    }

    @DeleteMapping("/guilds/{guildId}/queue/{uid}")
    public PlayerService.PlayerState removeFromQueue(@AuthenticationPrincipal OAuth2User user, @PathVariable long guildId,
                                                     @PathVariable String uid) {
        GuildAudioManager m = authorizeControl(user, guildId, "queue-remove");
        if (!players.removeFromQueue(m, uid)) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Not in queue");
        return playerState(user, guildId, m);
    }

    @PostMapping("/guilds/{guildId}/queue/{uid}/move")
    public PlayerService.PlayerState moveInQueue(@AuthenticationPrincipal OAuth2User user, @PathVariable long guildId,
                                                 @PathVariable String uid, @RequestBody MoveRequest req) {
        GuildAudioManager m = authorizeControl(user, guildId, "queue-move");
        if (!players.moveInQueue(m, uid, req.index())) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Not in queue");
        return playerState(user, guildId, m);
    }

    @GetMapping("/guilds/{guildId}/search")
    public List<Song> search(@AuthenticationPrincipal OAuth2User user, @PathVariable long guildId, @RequestParam String q) {
        String query = q.trim();
        if (query.isEmpty() || query.length() > MAX_QUERY) throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Invalid query");
        authorizeGuild(user, guildId, "search", query, AbuseControls.Category.SEARCH);
        List<Song> results = Search.search3(query).stream().limit(MAX_RESULTS).toList();
        catalog.remember(results);
        return results;
    }

    /** Search YouTube, or resolve a single pasted video link. Only available when YouTube is enabled. */
    @GetMapping("/guilds/{guildId}/youtube/search")
    public List<Song> searchYoutube(@AuthenticationPrincipal OAuth2User user, @PathVariable long guildId, @RequestParam String q) {
        if (!youtube.enabled()) throw new ResponseStatusException(HttpStatus.NOT_FOUND);
        String query = q.trim();
        if (query.isEmpty() || query.length() > MAX_YOUTUBE_QUERY) throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Invalid query");
        authorizeGuild(user, guildId, "youtube-search", query, AbuseControls.Category.SEARCH);
        try {
            return youtube.search(query);
        } catch (YoutubeService.TooLongException e) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, e.getMessage());
        } catch (IllegalArgumentException e) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Only single YouTube video links are supported");
        }
    }

    /** Queue a song returned by a recent search. Loading is asynchronous, so the track may appear a moment later. */
    @PostMapping("/guilds/{guildId}/queue")
    @ResponseStatus(HttpStatus.ACCEPTED)
    public PlayerService.PlayerState add(@AuthenticationPrincipal OAuth2User user, @PathVariable long guildId,
                                         @RequestBody AddRequest req) {
        Song.Source source = parseSource(req.source());
        if (source == Song.Source.YOUTUBE && !youtube.enabled()) throw new ResponseStatusException(HttpStatus.NOT_FOUND);
        Song song = req.songId() == null ? null : catalog.find(source, req.songId()).orElse(null);
        GuildAudioManager m = authorizeControl(user, guildId, "queue-add",
                song == null ? req.songId() : song.artist() + " - " + song.title(), AbuseControls.Category.ACTION);
        if (song == null) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Unknown song, search again");
        PlayerService.PlayerState state = playerState(user, guildId, m);
        if (state.queue().size() >= abuse.maxQueue()) throw new ResponseStatusException(HttpStatus.CONFLICT, "The queue is full");
        if (!state.connected()) throw new ResponseStatusException(HttpStatus.CONFLICT, "The bot is not in a voice channel");
        players.enqueue(song, Snowflake.of(guildId));
        return state;
    }

    private static Song.Source parseSource(String source) {
        if (source == null || source.isBlank() || source.equalsIgnoreCase("subsonic")) return Song.Source.SUBSONIC;
        if (source.equalsIgnoreCase("youtube")) return Song.Source.YOUTUBE;
        throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Unknown source");
    }
}
