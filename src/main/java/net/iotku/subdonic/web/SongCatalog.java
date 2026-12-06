package net.iotku.subdonic.web;

import net.iotku.subdonic.api.v1.dto.Song;
import org.springframework.stereotype.Component;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;

/**
 * Remembers recent search results so the web client can queue a song by id alone. The server never trusts
 * client-supplied titles/artists (they end up in Discord messages), only ids it has itself returned.
 * Entries are keyed by source as well as id, so a Subsonic id can never be mistaken for a YouTube video.
 */
@Component
public class SongCatalog {
    private static final int MAX = 2000;
    private final Map<String, Song> recent = new LinkedHashMap<>(256, 0.75f, true) {
        @Override protected boolean removeEldestEntry(Map.Entry<String, Song> eldest) { return size() > MAX; }
    };

    private static String key(Song.Source source, String id) {
        return source.name() + ":" + id;
    }

    public synchronized void remember(Iterable<Song> songs) {
        for (Song s : songs) if (s.id() != null) recent.put(key(s.source(), s.id()), s);
    }

    public synchronized Optional<Song> find(String id) {
        return find(Song.Source.SUBSONIC, id);
    }

    public synchronized Optional<Song> find(Song.Source source, String id) {
        if (source == null || id == null) return Optional.empty();
        return Optional.ofNullable(recent.get(key(source, id)));
    }
}
