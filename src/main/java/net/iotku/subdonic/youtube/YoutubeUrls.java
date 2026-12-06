package net.iotku.subdonic.youtube;

import java.net.URI;
import java.net.URISyntaxException;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Pattern;

/** Strict parsing of single-video YouTube links. Anything else is treated as a search query, never as a URL to load. */
public final class YoutubeUrls {
    private static final Pattern VIDEO_ID = Pattern.compile("[A-Za-z0-9_-]{11}");
    private static final Set<String> HOSTS = Set.of("youtube.com", "www.youtube.com", "m.youtube.com", "music.youtube.com");

    private YoutubeUrls() {}

    public static boolean isVideoId(String id) {
        return id != null && VIDEO_ID.matcher(id).matches();
    }

    /** Whether the input looks like a link at all (so it should not be sent to YouTube search as text). */
    public static boolean looksLikeUrl(String input) {
        String s = input.trim().toLowerCase();
        return s.startsWith("http://") || s.startsWith("https://") || s.startsWith("www.") || s.startsWith("youtu.be/")
                || s.startsWith("youtube.com/") || s.startsWith("m.youtube.com/") || s.startsWith("music.youtube.com/");
    }

    /** The video id of a single-video YouTube link, or empty. Playlist parameters are ignored. */
    public static Optional<String> videoId(String input) {
        if (input == null) return Optional.empty();
        String s = input.trim();
        if (!s.contains("://")) s = "https://" + s;
        URI uri;
        try {
            uri = new URI(s);
        } catch (URISyntaxException e) {
            return Optional.empty();
        }
        String scheme = uri.getScheme(), host = uri.getHost(), path = uri.getPath();
        if (scheme == null || !(scheme.equalsIgnoreCase("https") || scheme.equalsIgnoreCase("http"))) return Optional.empty();
        if (host == null || path == null || uri.getUserInfo() != null || uri.getPort() != -1) return Optional.empty();
        host = host.toLowerCase();
        String id = null;
        if (host.equals("youtu.be")) {
            id = path.startsWith("/") ? path.substring(1) : null;
        } else if (HOSTS.contains(host)) {
            if (path.equals("/watch")) id = queryParam(uri.getRawQuery(), "v");
            else if (path.startsWith("/shorts/")) id = path.substring("/shorts/".length());
            else if (path.startsWith("/live/")) id = path.substring("/live/".length());
        }
        if (id != null && id.endsWith("/")) id = id.substring(0, id.length() - 1);
        return isVideoId(id) ? Optional.of(id) : Optional.empty();
    }

    private static String queryParam(String rawQuery, String name) {
        if (rawQuery == null) return null;
        for (String part : rawQuery.split("&")) {
            int eq = part.indexOf('=');
            if (eq > 0 && part.substring(0, eq).equals(name)) return part.substring(eq + 1);
        }
        return null;
    }

    public static String watchUrl(String videoId) {
        if (!isVideoId(videoId)) throw new IllegalArgumentException("Not a video id");
        return "https://www.youtube.com/watch?v=" + videoId;
    }
}
