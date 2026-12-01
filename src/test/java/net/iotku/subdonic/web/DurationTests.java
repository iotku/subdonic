package net.iotku.subdonic.web;

import com.sedmelluq.discord.lavaplayer.tools.Units;
import com.sedmelluq.discord.lavaplayer.track.AudioTrack;
import net.iotku.subdonic.api.v1.dto.Song;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class DurationTests {
    private static AudioTrack track(long duration, Song song) {
        AudioTrack t = mock(AudioTrack.class);
        when(t.getDuration()).thenReturn(duration);
        when(t.getUserData()).thenReturn(song);
        return t;
    }

    @Test
    void prefersLavaplayerWhenKnown() {
        assertEquals(200_000, PlayerService.durationOf(track(200_000, new Song("t", "a", "b", "2000", "1", 190))));
    }

    @Test
    void fallsBackToSubsonicDurationWhenStreamLengthUnknown() {
        assertEquals(190_000, PlayerService.durationOf(track(Units.DURATION_MS_UNKNOWN, new Song("t", "a", "b", "2000", "1", 190))));
    }

    @Test
    void unknownEverywhereIsMinusOne() {
        assertEquals(-1, PlayerService.durationOf(track(Units.DURATION_MS_UNKNOWN, new Song("t", "a", "b", "2000", "1"))));
    }
}
