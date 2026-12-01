package net.iotku.subdonic.api.v1.dto;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

/**
 * @param duration length in seconds as reported by Subsonic, or null if unknown
 * @param coverArt Subsonic cover art id, or null. <b>Web panel only</b>: never put cover art in Discord messages,
 *                 we can't vouch for what is in users' music libraries.
 */
@JsonIgnoreProperties(ignoreUnknown = true)
public record Song(String title, String artist, String album, String year, String id, Integer duration, String coverArt) {
    public Song(String title, String artist, String album, String year, String id) {
        this(title, artist, album, year, id, null, null);
    }

    public Song(String title, String artist, String album, String year, String id, Integer duration) {
        this(title, artist, album, year, id, duration, null);
    }

    public static final Song DEFAULT = new Song(
            "No song playing",
            "",
            "",
            "",
            ""
    );
}
