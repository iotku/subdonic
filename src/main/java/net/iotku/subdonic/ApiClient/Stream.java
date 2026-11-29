package net.iotku.subdonic.ApiClient;

import net.iotku.subdonic.api.v1.dto.Song;
import net.iotku.subdonic.subsonic.SubsonicService;

/**
 * Resolves the direct Subsonic stream URL for a song, in-process.
 * <p>
 * LavaPlayer is given the Subsonic URL directly (rather than audio proxied through our own API), as proxied
 * bytes would occasionally trip LavaPlayer's decoder and stop playback. The URL carries Subsonic credentials,
 * so it must never leave this process (e.g. via an HTTP endpoint or a log line).
 */
public class Stream {
    private static volatile SubsonicService service;

    private Stream() {}

    public static void init(SubsonicService subsonicService) {
        service = subsonicService;
    }

    public static String getStreamUrl(Song song) {
        SubsonicService s = service;
        if (s == null) {
            throw new IllegalStateException("Stream not initialised with a SubsonicService");
        }
        return s.streamUrl(song);
    }
}
