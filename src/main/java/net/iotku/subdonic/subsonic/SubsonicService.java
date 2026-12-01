package net.iotku.subdonic.subsonic;

import com.fasterxml.jackson.databind.JsonNode;
import net.beardbot.subsonic.client.Subsonic;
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
                        child.getDuration()
                ))
                .filter(SubsonicFilter.taglessSong).toList();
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
        return Arrays.stream(songs).filter(SubsonicFilter.taglessSong).toList();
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
