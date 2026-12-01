package net.iotku.subdonic.bot;

import com.sedmelluq.discord.lavaplayer.player.AudioPlayer;
import com.sedmelluq.discord.lavaplayer.track.AudioTrack;
import com.sedmelluq.discord.lavaplayer.track.AudioTrackEndReason;
import net.iotku.subdonic.api.v1.dto.Song;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class SchedulerHistoryTests {
    private static AudioTrack track(String id, long position) {
        AudioTrack t = mock(AudioTrack.class);
        when(t.getUserData()).thenReturn(new Song(id, "a", "b", "2000", id));
        when(t.isSeekable()).thenReturn(true);
        when(t.getPosition()).thenReturn(position);
        when(t.makeClone()).thenAnswer(i -> track(id, 0));
        return t;
    }

    @Test
    void previousRestartsTrackPlayedForAWhile() {
        AudioPlayer player = mock(AudioPlayer.class);
        AudioTrack current = track("cur", 10_000);
        when(player.getPlayingTrack()).thenReturn(current);
        AudioTrackScheduler s = new AudioTrackScheduler(player);

        assertTrue(s.previous());
        verify(current).setPosition(0);
    }

    @Test
    void previousReplaysHistoryAndRequeuesCurrent() {
        AudioPlayer player = mock(AudioPlayer.class);
        AudioTrackScheduler s = new AudioTrackScheduler(player);
        AudioTrack first = track("first", 0);
        s.onTrackEnd(player, first, AudioTrackEndReason.FINISHED);
        assertTrue(s.hasPrevious());

        AudioTrack current = track("cur", 1_000);
        when(player.getPlayingTrack()).thenReturn(current);
        when(player.startTrack(any(), eq(false))).thenReturn(true);

        assertTrue(s.previous());
        assertFalse(s.hasPrevious());
        assertEquals(1, s.getQueue().size());
        assertEquals("cur", ((Song) s.getQueue().peek().getUserData()).id());
        verify(player).startTrack(any(), eq(false));
    }

    @Test
    void previousWithNothingReturnsFalse() {
        AudioTrackScheduler s = new AudioTrackScheduler(mock(AudioPlayer.class));
        assertFalse(s.previous());
    }

    @Test
    void loadFailedAndCleanupAreNotRecorded() {
        AudioPlayer player = mock(AudioPlayer.class);
        AudioTrackScheduler s = new AudioTrackScheduler(player);
        s.onTrackEnd(player, track("x", 0), AudioTrackEndReason.LOAD_FAILED);
        s.onTrackEnd(player, track("y", 0), AudioTrackEndReason.CLEANUP);
        assertFalse(s.hasPrevious());
    }

    private static AudioTrackScheduler queueOf(String... ids) {
        AudioPlayer player = mock(AudioPlayer.class); // startTrack returns false, so play() queues
        AudioTrackScheduler s = new AudioTrackScheduler(player);
        for (String id : ids) s.play(track(id, 0));
        return s;
    }

    private static java.util.List<String> order(AudioTrackScheduler s) {
        return s.snapshot().stream().map(t -> ((Song) t.getUserData()).id()).toList();
    }

    private static String uid(AudioTrackScheduler s, int index) {
        return s.idOf(s.snapshot().get(index));
    }

    @Test
    void moveReordersQueue() {
        AudioTrackScheduler s = queueOf("a", "b", "c");
        assertTrue(s.move(uid(s, 2), 0));
        assertEquals(java.util.List.of("c", "a", "b"), order(s));
        assertTrue(s.move(uid(s, 0), 99)); // clamped to the end
        assertEquals(java.util.List.of("a", "b", "c"), order(s));
        assertTrue(s.move(uid(s, 1), -5)); // clamped to the front
        assertEquals(java.util.List.of("b", "a", "c"), order(s));
    }

    @Test
    void removeAndUnknownIds() {
        AudioTrackScheduler s = queueOf("a", "b");
        assertTrue(s.remove(uid(s, 0)));
        assertEquals(java.util.List.of("b"), order(s));
        assertFalse(s.remove("nope"));
        assertFalse(s.move("nope", 0));
    }

    @Test
    void idsAreStableAndUnique() {
        AudioTrackScheduler s = queueOf("a", "a"); // same song queued twice
        assertEquals(uid(s, 0), uid(s, 0));
        assertNotEquals(uid(s, 0), uid(s, 1));
    }
}
