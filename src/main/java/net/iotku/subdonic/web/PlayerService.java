package net.iotku.subdonic.web;

import com.sedmelluq.discord.lavaplayer.player.AudioPlayer;
import com.sedmelluq.discord.lavaplayer.tools.Units;
import com.sedmelluq.discord.lavaplayer.track.AudioTrack;
import discord4j.common.util.Snowflake;
import net.iotku.subdonic.api.v1.dto.Song;
import net.iotku.subdonic.bot.AudioTrackScheduler;
import net.iotku.subdonic.bot.GuildAudioManager;
import net.iotku.subdonic.youtube.YoutubeService;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.util.List;
import java.util.Objects;

/** Player operations behind the web API. Authorization is the caller's job. */
@Service
public class PlayerService {
    private final YoutubeService youtube;

    public PlayerService(YoutubeService youtube) {
        this.youtube = youtube;
    }

    public record TrackView(String uid, String id, String title, String artist, String album, long durationMs, String coverArt,
                            Song.Source source) {}

    public record PlayerState(boolean connected, boolean paused, TrackView nowPlaying, long positionMs,
                              boolean seekable, int volume, int defaultVolume, boolean hasPrevious,
                              List<TrackView> queue, boolean inSameVoiceChannel, boolean userInVoiceChannel,
                              String userVoiceChannelName, String botVoiceChannelName) {}

    /**
     * Track length in ms, or -1 if unknown. Lavaplayer only knows the length when the HTTP stream reports it
     * (it says Long.MAX_VALUE otherwise, e.g. for transcoded streams), so fall back to Subsonic's duration.
     */
    static long durationOf(AudioTrack t) {
        long d = t.getDuration();
        if (d > 0 && d != Units.DURATION_MS_UNKNOWN) return d;
        if (t.getUserData() instanceof Song s && s.duration() != null && s.duration() > 0) return s.duration() * 1000L;
        return -1;
    }

    private static TrackView view(AudioTrack t, AudioTrackScheduler sched) {
        String uid = sched.idOf(t);
        Object data = t.getUserData();
        if (data instanceof Song s) return new TrackView(uid, s.id(), s.title(), s.artist(), s.album(), durationOf(t), s.coverArt(), s.source());
        return new TrackView(uid, null, t.getInfo().title, t.getInfo().author, null, durationOf(t), null, null);
    }

    public PlayerState state(GuildAudioManager m) {
        return state(m, GuildAccess.VoiceStatus.NONE);
    }

    public PlayerState state(GuildAudioManager m, GuildAccess.VoiceStatus voice) {
        GuildAccess.VoiceStatus vs = voice == null ? GuildAccess.VoiceStatus.NONE : voice;
        AudioPlayer player = m.getPlayer();
        AudioTrack current = player.getPlayingTrack();
        boolean connected = m.getConnection()
                .map(c -> Objects.equals(c.isConnected().timeout(Duration.ofSeconds(2)).onErrorReturn(false).block(), true))
                .orElse(false);
        AudioTrackScheduler sched = m.getScheduler();
        return new PlayerState(
                connected,
                player.isPaused(),
                current == null ? null : view(current, sched),
                current == null ? 0 : current.getPosition(),
                current != null && current.isSeekable(),
                player.getVolume(),
                GuildAudioManager.DEFAULT_VOLUME,
                sched.hasPrevious(),
                sched.snapshot().stream().map(t -> view(t, sched)).toList(),
                vs.inSameChannel(),
                vs.userInVoice(),
                vs.userChannelName(),
                vs.botChannelName());
    }

    public void pause(GuildAudioManager m) { m.getPlayer().setPaused(true); }

    public void resume(GuildAudioManager m) { m.getPlayer().setPaused(false); }

    /** Clear the queue and stop the current track (not a pause: playback cannot be resumed). */
    public void clear(GuildAudioManager m) {
        m.getScheduler().clear();
        m.getPlayer().setPaused(false);
        m.getPlayer().stopTrack();
    }

    /** Clear everything and leave the voice channel. */
    public void disconnect(GuildAudioManager m) {
        clear(m);
        m.getConnection().ifPresent(c -> c.disconnect().subscribe(null, e -> {}));
    }

    public boolean next(GuildAudioManager m) { return m.getScheduler().skip(); }

    public boolean previous(GuildAudioManager m) { return m.getScheduler().previous(); }

    public boolean seek(GuildAudioManager m, long positionMs) {
        AudioTrack t = m.getPlayer().getPlayingTrack();
        if (t == null || !t.isSeekable()) return false;
        long max = durationOf(t) > 0 ? durationOf(t) : Long.MAX_VALUE;
        t.setPosition(Math.max(0, Math.min(positionMs, max)));
        return true;
    }

    public boolean removeFromQueue(GuildAudioManager m, String uid) { return m.getScheduler().remove(uid); }

    public boolean moveInQueue(GuildAudioManager m, String uid, int index) { return m.getScheduler().move(uid, index); }

    /** Load a (previously searched) song and queue it; loading is asynchronous. */
    public void enqueue(Song song, Snowflake guildId) {
        if (song.isYoutube()) youtube.enqueue(song, guildId);
        else AudioTrackScheduler.loadTrack(song, guildId);
    }

    public void volume(GuildAudioManager m, int volume) {
        m.getPlayer().setVolume(Math.max(0, Math.min(100, volume)));
    }
}
