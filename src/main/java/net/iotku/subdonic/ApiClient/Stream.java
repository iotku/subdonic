package net.iotku.subdonic.ApiClient;

import net.beardbot.subsonic.client.Subsonic;
import net.iotku.subdonic.api.v1.dto.Song;

/**
 * Resolves the direct Subsonic stream URL for a song, in-process.
 * <p>
 * LavaPlayer is given the Subsonic URL directly (rather than audio proxied through our own API), as proxied
 * bytes would occasionally trip LavaPlayer's decoder and stop playback. The URL carries Subsonic credentials,
 * so it must never leave this process (e.g. via an HTTP endpoint or a log line).
 */
public class Stream {
    private static volatile Subsonic subsonic;

    private Stream() {}

    public static void init(Subsonic client) {
        subsonic = client;
    }

    public static String getStreamUrl(Song song) {
        Subsonic client = subsonic;
        if (client == null) {
            throw new IllegalStateException("Stream not initialised with a Subsonic client");
        }
        // ! NOTE: spaces in the URL (e.g. from the subsonic client name) will DOOM YOU !
        return client.media().stream(song.id()).getUrl()
                .toString()
                .replace(" ", "%20");
    }
}
