package net.iotku.subdonic.web;

import net.iotku.subdonic.api.v1.dto.Song;
import org.springframework.stereotype.Component;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;

/**
 * Remembers recent search results so the web client can queue a song by id alone. The server never trusts
 * client-supplied titles/artists (they end up in Discord messages), only ids it has itself returned.
 */
@Component
public class SongCatalog {
    private static final int MAX = 2000;
    private final Map<String, Song> recent = new LinkedHashMap<>(256, 0.75f, true) {
        @Override protected boolean removeEldestEntry(Map.Entry<String, Song> eldest) { return size() > MAX; }
    };

    public synchronized void remember(Iterable<Song> songs) {
        for (Song s : songs) if (s.id() != null) recent.put(s.id(), s);
    }

    public synchronized Optional<Song> find(String id) {
        return Optional.ofNullable(recent.get(id));
    }
}
