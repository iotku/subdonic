package net.iotku.subdonic.subsonic;

import net.iotku.subdonic.api.v1.dto.Song;

import java.util.List;

/**
 * Clean DTOs for Subsonic library browsing, deliberately omitting raw file paths or server internals.
 */
public final class LibraryDtos {
    private LibraryDtos() {}

    public record ArtistSummary(String id, String name, int albumCount, String coverArt) {}

    public record ArtistIndex(String name, List<ArtistSummary> artists) {}

    public record AlbumSummary(String id, String name, String artist, String artistId, Integer year,
                               int songCount, int duration, String coverArt) {}

    public record ArtistDetail(String id, String name, String coverArt, List<AlbumSummary> albums) {}

    public record AlbumDetail(String id, String name, String artist, String artistId, Integer year,
                              String coverArt, List<Song> songs) {}

    public record MusicFolderInfo(int id, String name) {}

    public record DirectoryEntry(String id, String name, boolean dir, String coverArt) {}

    public record FolderIndex(String name, List<DirectoryEntry> entries) {}

    public record DirectoryDetail(String id, String parentId, String name,
                                  List<DirectoryEntry> directories, List<Song> songs) {}

    public record SearchResults(List<ArtistSummary> artists, List<AlbumSummary> albums, List<Song> songs,
                                int songOffset, int songCount, boolean hasMoreSongs,
                                int albumOffset, int albumCount, boolean hasMoreAlbums) {}
}
