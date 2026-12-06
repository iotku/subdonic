package net.iotku.subdonic.youtube;

import com.fasterxml.jackson.databind.ObjectMapper;
import net.iotku.subdonic.api.v1.dto.Song;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class SongSourceTests {
    @Test
    void songsWithoutASourceAreSubsonic() throws Exception {
        Song s = new ObjectMapper().readValue("{\"title\":\"t\",\"id\":\"1\"}", Song.class);
        assertEquals(Song.Source.SUBSONIC, s.source());
        assertFalse(s.isYoutube());
        assertEquals(Song.Source.SUBSONIC, new Song("t", "a", "b", "2000", "1", 10, "art").source());
    }

    @Test
    void youtubeTracksMapToYoutubeSongs() {
        var info = new com.sedmelluq.discord.lavaplayer.track.AudioTrackInfo(
                "Title", "Channel", 215_000, "dQw4w9WgXcQ", false, "https://www.youtube.com/watch?v=dQw4w9WgXcQ");
        Song s = YoutubeService.toSong(info);
        assertTrue(s.isYoutube());
        assertEquals("dQw4w9WgXcQ", s.id());
        assertEquals("dQw4w9WgXcQ", s.coverArt());
        assertEquals(215, s.duration());
        assertEquals("Channel", s.artist());
    }
}
