package net.iotku.subdonic.youtube;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;

class YoutubeUrlsTests {
    private static final String ID = "dQw4w9WgXcQ";

    @ParameterizedTest
    @ValueSource(strings = {
            "https://www.youtube.com/watch?v=dQw4w9WgXcQ",
            "https://youtube.com/watch?v=dQw4w9WgXcQ&list=PL123&index=2",
            "https://www.youtube.com/watch?list=PL123&v=dQw4w9WgXcQ",
            "http://m.youtube.com/watch?v=dQw4w9WgXcQ",
            "https://music.youtube.com/watch?v=dQw4w9WgXcQ&si=abc",
            "https://youtu.be/dQw4w9WgXcQ",
            "https://youtu.be/dQw4w9WgXcQ?t=42",
            "youtu.be/dQw4w9WgXcQ",
            "www.youtube.com/watch?v=dQw4w9WgXcQ",
            "https://www.youtube.com/shorts/dQw4w9WgXcQ",
            "  https://www.youtube.com/watch?v=dQw4w9WgXcQ  ",
    })
    void acceptsSingleVideoLinks(String url) {
        assertEquals(Optional.of(ID), YoutubeUrls.videoId(url));
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "https://www.youtube.com/playlist?list=PL123",
            "https://www.youtube.com/watch?v=short",
            "https://www.youtube.com/watch?v=dQw4w9WgXcQxx",
            "https://youtube.com.evil.com/watch?v=dQw4w9WgXcQ",
            "https://evil.com/youtube.com/watch?v=dQw4w9WgXcQ",
            "https://www.youtube.com@evil.com/watch?v=dQw4w9WgXcQ",
            "https://user@www.youtube.com/watch?v=dQw4w9WgXcQ",
            "https://www.youtube.com:8080/watch?v=dQw4w9WgXcQ",
            "ftp://youtu.be/dQw4w9WgXcQ",
            "file:///etc/passwd",
            "https://www.youtube.com/channel/UC123",
            "dQw4w9WgXcQ",
            "never gonna give you up",
            "",
    })
    void rejectsEverythingElse(String url) {
        assertEquals(Optional.empty(), YoutubeUrls.videoId(url));
    }

    @Test
    void recognisesLinksSoTheyAreNotSearchedAsText() {
        assertTrue(YoutubeUrls.looksLikeUrl("https://evil.example/x"));
        assertTrue(YoutubeUrls.looksLikeUrl("www.youtube.com/playlist?list=PL1"));
        assertFalse(YoutubeUrls.looksLikeUrl("artist - title"));
    }

    @Test
    void watchUrlOnlyForValidIds() {
        assertEquals("https://www.youtube.com/watch?v=" + ID, YoutubeUrls.watchUrl(ID));
        assertThrows(IllegalArgumentException.class, () -> YoutubeUrls.watchUrl("x&list=1"));
    }
}
