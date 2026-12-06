package net.iotku.subdonic.subsonic;

import com.fasterxml.jackson.databind.JsonNode;
import net.beardbot.subsonic.client.Subsonic;
import net.beardbot.subsonic.client.api.media.CoverArtParams;
import net.beardbot.subsonic.client.api.media.StreamParams;
import net.beardbot.subsonic.client.api.search.SearchParams;
import net.beardbot.subsonic.client.base.SubsonicIncompatibilityException;
import net.iotku.subdonic.ApiClient.Http;
import net.iotku.subdonic.api.v1.dto.Song;
import net.iotku.subdonic.api.v1.filter.SubsonicFilter;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.io.InputStream;
import java.net.http.HttpResponse;
import java.util.Arrays;
import java.util.List;
import java.util.Map;

/**
 * In-process access to the Subsonic server.
 * <p>
 * Deliberately NOT exposed over HTTP: the web API is meant to become public (behind Discord OAuth), and nothing
 * Subsonic-specific — endpoints, credentialed URLs or file paths — should be reachable through it.
 */
@Service
public class SubsonicService {
    private static final Logger log = LoggerFactory.getLogger(SubsonicService.class);
    private final SubsonicConfig config;
    private final Subsonic subsonic;

    public SubsonicService(SubsonicConfig config, Subsonic subsonic) {
        this.config = config;
        this.subsonic = subsonic;
    }

    /**
     * Check that the Subsonic server is reachable and compatible, logging the outcome.
     * @return true if connected
     */
    public boolean testConnection() {
        try {
            if (subsonic.testConnection()) {
                log.info("Connected to Subsonic server {}", config.getServerURL());
                return true;
            }
            log.error("Failed to connect to {} with user {}", config.getServerURL(), config.getUser());
        } catch (SubsonicIncompatibilityException e) {
            log.error("Subsonic server {} not compatible with client", config.getServerURL());
        } catch (RuntimeException e) {
            log.error("Failed to connect to {}: {}", config.getServerURL(), e.getMessage());
        }
        return false;
    }

    /**
     * Subsonic API search3 method (ID3 tag based search)
     * <a href="https://www.subsonic.org/pages/api.jsp#search3">API Reference: search3</a>
     * @param query String describing song title / artist (e.g. "two trucks lemon demon")
     * @return songs relating to the query, with untagged files filtered out
     */
    public List<Song> search3(String query) {
        query = query.replace(" - ", " "); // Make "artist - title" queries more reliable
        SearchParams sp = SearchParams.create();
        sp.songCount(50); // up to 10 pages of 5
        return subsonic.searching().search3(query, sp).getSongs().stream()
                .map(child -> new Song(
                        child.getTitle(),
                        child.getArtist(),
                        child.getAlbum(),
                        child.getYear() != null ? child.getYear().toString() : null,
                        child.getId(),
                        child.getDuration(),
                        child.getCoverArtId()
                ))
                .filter(SubsonicFilter.taglessSong)
                .peek(this::rememberArt)
                .toList();
    }

    /**
     * Subsonic API getRandomSongs method
     * @param size how many random songs to request
     * @return random songs, with untagged files filtered out
     */
    public List<Song> randomSongs(int size) throws IOException, InterruptedException {
        String urlStr = subsonic.createUrl(
                        "getRandomSongs.view",
                        Map.of("size", List.of(String.valueOf(size)))
                ).toString()
                .replace(" ", "%20")
                .replace("&f=xml", "&f=json"); // NOTE: createUrl enforces &f=xml, so we rewrite this

        HttpResponse<String> response = Http.makeGetRequest(urlStr);
        if (response.statusCode() != 200) {
            throw new IOException("Subsonic getRandomSongs returned status " + response.statusCode());
        }

        JsonNode songsNode = Http.MAPPER.readTree(response.body())
                .path("subsonic-response")
                .path("randomSongs")
                .path("song");

        Song[] songs = Http.MAPPER.treeToValue(songsNode, Song[].class);
        if (songs == null) return List.of();
        // NOTE: Fairly unlikely to only have invalid songs, but maybe consider requesting multiple songs to be sure.
        return Arrays.stream(songs).filter(SubsonicFilter.taglessSong).peek(this::rememberArt).toList();
    }

    // ---- cover art (web panel only; never sent to Discord) ----

    /** A fetched, validated image. */
    public record CoverArt(byte[] data, String contentType) {}

    private static final int ART_SIZE_PX = 512;
    private static final int ART_MAX_BYTES = 2 * 1024 * 1024;
    private static final int KNOWN_ART_MAX = 5000;

    /** Only ids that came back from our own searches can be fetched, so clients can't probe arbitrary Subsonic ids. */
    private final Map<String, Boolean> knownArt = java.util.Collections.synchronizedMap(
            new java.util.LinkedHashMap<>(256, 0.75f, true) {
                @Override protected boolean removeEldestEntry(Map.Entry<String, Boolean> e) { return size() > KNOWN_ART_MAX; }
            });

    private void rememberArt(Song song) {
        if (song.coverArt() != null && !song.coverArt().isBlank()) knownArt.put(song.coverArt(), Boolean.TRUE);
    }

    /**
     * Fetch (resized) cover art for an id we've previously returned in a song. The bytes are sniffed and only
     * JPEG/PNG/GIF/WebP are accepted, with a size cap: the server's reported type is never trusted, so SVG/HTML
     * disguised as an image is dropped.
     * @return the image, or empty if unknown, missing, oversized or not a plain raster image
     */
    public java.util.Optional<CoverArt> coverArt(String id) {
        if (id == null || !knownArt.containsKey(id)) return java.util.Optional.empty();
        try {
            String url = subsonic.media().getCoverArt(id, CoverArtParams.create().size(ART_SIZE_PX)).getUrl()
                    .toString().replace(" ", "%20"); // contains credentials: never log
            HttpResponse<InputStream> resp = Http.makeGetRequestStream(url);
            try (InputStream in = resp.body()) {
                if (resp.statusCode() != 200) return java.util.Optional.empty();
                byte[] data = in.readNBytes(ART_MAX_BYTES + 1);
                if (data.length > ART_MAX_BYTES) return java.util.Optional.empty();
                String type = sniffImageType(data);
                return type == null ? java.util.Optional.empty() : java.util.Optional.of(new CoverArt(data, type));
            }
        } catch (IOException e) {
            log.debug("Cover art fetch failed: {}", e.getMessage());
            return java.util.Optional.empty();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return java.util.Optional.empty();
        } catch (RuntimeException e) {
            log.debug("Cover art request failed: {}", e.getMessage());
            return java.util.Optional.empty();
        }
    }

    public static String sniffImageType(byte[] d) {
        if (d.length >= 3 && (d[0] & 0xFF) == 0xFF && (d[1] & 0xFF) == 0xD8 && (d[2] & 0xFF) == 0xFF) return "image/jpeg";
        if (d.length >= 8 && (d[0] & 0xFF) == 0x89 && d[1] == 'P' && d[2] == 'N' && d[3] == 'G') return "image/png";
        if (d.length >= 6 && d[0] == 'G' && d[1] == 'I' && d[2] == 'F' && d[3] == '8') return "image/gif";
        if (d.length >= 12 && d[0] == 'R' && d[1] == 'I' && d[2] == 'F' && d[3] == 'F'
                && d[8] == 'W' && d[9] == 'E' && d[10] == 'B' && d[11] == 'P') return "image/webp";
        return null;
    }

    /**
     * Direct Subsonic stream URL for a song. It carries Subsonic credentials, so it must never leave this process
     * (e.g. via an HTTP endpoint or a log line).
     */
    public String streamUrl(Song song) {
        // ! NOTE: spaces in the URL (e.g. from the subsonic client name) will DOOM YOU !
        // format=raw asks for the original file untouched; otherwise the server may transcode per its player settings,
        // which yields a stream with no known length (and no seeking). maxBitRate(0) = no limit.
        StreamParams params = StreamParams.create().format("raw").maxBitRate(0);
        return subsonic.media().stream(song.id(), params).getUrl()
                .toString()
                .replace(" ", "%20");
    }
}
