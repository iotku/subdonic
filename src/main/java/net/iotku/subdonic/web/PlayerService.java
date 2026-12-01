package net.iotku.subdonic.web;

import com.sedmelluq.discord.lavaplayer.player.AudioPlayer;
import com.sedmelluq.discord.lavaplayer.track.AudioTrack;
import net.iotku.subdonic.api.v1.dto.Song;
import net.iotku.subdonic.bot.AudioTrackScheduler;
import net.iotku.subdonic.bot.GuildAudioManager;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.util.List;
import java.util.Objects;

/** Player operations behind the web API. Authorization is the caller's job. */
@Service
public class PlayerService {
    public record TrackView(String id, String title, String artist, String album, long durationMs) {}

    public record PlayerState(boolean connected, boolean paused, TrackView nowPlaying, long positionMs,
                              boolean seekable, int volume, boolean hasPrevious, List<TrackView> queue) {}

    private static TrackView view(AudioTrack t) {
        Object data = t.getUserData();
        if (data instanceof Song s) return new TrackView(s.id(), s.title(), s.artist(), s.album(), t.getDuration());
        return new TrackView(null, t.getInfo().title, t.getInfo().author, null, t.getDuration());
    }

    public PlayerState state(GuildAudioManager m) {
        AudioPlayer player = m.getPlayer();
        AudioTrack current = player.getPlayingTrack();
        boolean connected = m.getConnection()
                .map(c -> Objects.equals(c.isConnected().timeout(Duration.ofSeconds(2)).onErrorReturn(false).block(), true))
                .orElse(false);
        AudioTrackScheduler sched = m.getScheduler();
        return new PlayerState(
                connected,
                player.isPaused(),
                current == null ? null : view(current),
                current == null ? 0 : current.getPosition(),
                current != null && current.isSeekable(),
                player.getVolume(),
                sched.hasPrevious(),
                sched.getQueue().stream().map(PlayerService::view).toList());
    }

    public void pause(GuildAudioManager m) { m.getPlayer().setPaused(true); }

    public void resume(GuildAudioManager m) { m.getPlayer().setPaused(false); }

    /** Clear the queue and stop the current track (not a pause: playback cannot be resumed). */
    public void clear(GuildAudioManager m) {
        m.getScheduler().clear();
        m.getPlayer().setPaused(false);
        m.getPlayer().stopTrack();
    }

    public boolean next(GuildAudioManager m) { return m.getScheduler().skip(); }

    public boolean previous(GuildAudioManager m) { return m.getScheduler().previous(); }

    public boolean seek(GuildAudioManager m, long positionMs) {
        AudioTrack t = m.getPlayer().getPlayingTrack();
        if (t == null || !t.isSeekable()) return false;
        t.setPosition(Math.max(0, Math.min(positionMs, t.getDuration())));
        return true;
    }

    public void volume(GuildAudioManager m, int volume) {
        m.getPlayer().setVolume(Math.max(0, Math.min(100, volume)));
    }
}
