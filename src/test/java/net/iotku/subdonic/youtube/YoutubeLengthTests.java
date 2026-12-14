package net.iotku.subdonic.youtube;

import com.sedmelluq.discord.lavaplayer.tools.Units;
import net.iotku.subdonic.web.SongCatalog;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class YoutubeLengthTests {
    // Disabled services build no source manager, so nothing here touches the network
    private static YoutubeService service(int maxMinutes) {
        return new YoutubeService(new YoutubeProperties(false, null, null, null, maxMinutes), new SongCatalog());
    }

    @Test
    void limitIsInclusive() {
        YoutubeService yt = service(60);
        assertEquals(60, yt.maxLengthMinutes());
        assertTrue(yt.allowedLength(60 * 60_000L));
        assertFalse(yt.allowedLength(60 * 60_000L + 1));
        assertTrue(yt.allowedLength(3 * 60_000L));
    }

    @Test
    void unknownLengthsAreRefusedWhenLimited() {
        YoutubeService yt = service(60);
        assertFalse(yt.allowedLength(0));
        assertFalse(yt.allowedLength(Units.DURATION_MS_UNKNOWN));
    }

    @Test
    void zeroMeansNoLimit() {
        YoutubeService yt = service(0);
        assertTrue(yt.allowedLength(24 * 3_600_000L));
        assertTrue(yt.allowedLength(Units.DURATION_MS_UNKNOWN));
    }

    @Test
    void negativeLimitIsRejected() {
        assertThrows(IllegalArgumentException.class, () -> new YoutubeProperties(true, null, null, null, -1));
    }
}
