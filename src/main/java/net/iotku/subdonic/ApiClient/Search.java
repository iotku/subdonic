package net.iotku.subdonic.ApiClient;

import net.iotku.subdonic.api.v1.dto.RankedSong;
import net.iotku.subdonic.api.v1.dto.Song;
import net.iotku.subdonic.bot.MessageCtx;
import net.iotku.subdonic.subsonic.SubsonicService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.util.Collections;
import java.util.List;

public class Search {
    private static final Logger log = LoggerFactory.getLogger(Search.class);

    private static volatile SubsonicService service;

    public static void init(SubsonicService subsonicService) {
        service = subsonicService;
    }

    private static SubsonicService service() {
        SubsonicService s = service;
        if (s == null) throw new IllegalStateException("Search not initialised with a SubsonicService");
        return s;
    }

    public static List<Song> search3(MessageCtx ctx, String query) {
        List<Song> ranked = search3(query);
        log.info("({}:{}) {}: {} results found for search {}", ctx.guildId().asLong(), ctx.channelId().asLong(), ctx.memberId().asLong(), ranked.size(), query);
        return ranked;
    }

    /** Search and rank songs without a chat context (e.g. from the web panel). */
    public static List<Song> search3(String query) {
        List<Song> results;
        try {
            results = service().search3(query);
        } catch (RuntimeException e) {
            log.warn("Subsonic search failed: {}", e.getMessage());
            return Collections.emptyList();
        }

        // Rank songs and return
        return results.stream()
                .map(song -> {
                    int score = 0;
                    if (song.title() != null && song.title().toLowerCase().contains(query.toLowerCase())) {
                        score += 10; // big weight for title match
                    }
                    if (song.album() != null && song.album().toLowerCase().contains(query.toLowerCase())) {
                        score += 1; // We probably aren't looking for an album so not super important
                    }
                    if (song.album() != null && song.album().toLowerCase().contains("live")) {
                        score -= 5; // Deprioritize live albums
                    }
                    if (song.artist() != null && song.artist().toLowerCase().contains(query.toLowerCase())) {
                        score += 5;
                    }
                    return new RankedSong(song, score);
                })
                .sorted((a, b) -> Integer.compare(b.score(), a.score()))
                .map(RankedSong::song)
                .toList();
    }

    /**
     * Get random songs from the Subsonic server
     * @param ctx MessageCtx to track usage
     * @param size how many random tracks to request from the API
     * @return a List of Songs returned from the API
     * @throws InterruptedException  if the calling thread is interrupted while waiting
     *                               for the HTTP request to complete
     */
    public static List<Song> random(MessageCtx ctx, int size) throws InterruptedException {
        List<Song> results;
        try {
            results = service().randomSongs(size);
        } catch (IOException | RuntimeException e) {
            log.warn("Subsonic random failed: {}", e.getMessage());
            return Collections.emptyList();
        }
        log.info("{} | {} random songs found. Requested {}", ctx, results.size(), size);
        return results;
    }

}
