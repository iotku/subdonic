package net.iotku.subdonic.api.v1.dto;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

/**
 * @param duration length in seconds as reported by the source, or null if unknown
 * @param coverArt Subsonic cover art id (or YouTube video id), or null. <b>Web panel only</b>: never put cover art in
 *                 Discord messages, we can't vouch for what is in users' music libraries.
 * @param source   where the song comes from; YouTube songs can only be queued from the web panel
 */
@JsonIgnoreProperties(ignoreUnknown = true)
public record Song(String title, String artist, String album, String year, String id, Integer duration, String coverArt,
                   Source source) {
    public enum Source { SUBSONIC, YOUTUBE }

    public Song {
        if (source == null) source = Source.SUBSONIC;
    }

    public Song(String title, String artist, String album, String year, String id) {
        this(title, artist, album, year, id, null, null);
    }

    public Song(String title, String artist, String album, String year, String id, Integer duration) {
        this(title, artist, album, year, id, duration, null);
    }

    public Song(String title, String artist, String album, String year, String id, Integer duration, String coverArt) {
        this(title, artist, album, year, id, duration, coverArt, Source.SUBSONIC);
    }

    public boolean isYoutube() {
        return source == Source.YOUTUBE;
    }

    public static final Song DEFAULT = new Song(
            "No song playing",
            "",
            "",
            "",
            ""
    );
}
