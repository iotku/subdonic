package net.iotku.subdonic.api.v1.dto;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

@JsonIgnoreProperties(ignoreUnknown = true)
public record Song(String title, String artist, String album, String year, String id, Integer duration) {
    /** @param duration length in seconds as reported by Subsonic, or null if unknown */
    public Song(String title, String artist, String album, String year, String id) {
        this(title, artist, album, year, id, null);
    }

    public static final Song DEFAULT = new Song(
            "No song playing",
            "",
            "",
            "",
            "",
            null
    );
}
