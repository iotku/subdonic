package net.iotku.subdonic.web;

import discord4j.common.util.Snowflake;
import net.beardbot.subsonic.client.api.lists.AlbumListType;
import net.iotku.subdonic.api.v1.dto.Song;
import net.iotku.subdonic.bot.GuildAudioManager;
import net.iotku.subdonic.bot.TestBot;
import net.iotku.subdonic.subsonic.LibraryDtos;
import net.iotku.subdonic.subsonic.SubsonicService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.security.oauth2.core.user.DefaultOAuth2User;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.RequestPostProcessor;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;

import java.util.List;
import java.util.Map;
import java.util.stream.IntStream;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.oauth2Login;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest(properties = {
        "discord.token=test-token",
        "subsonic.url=http://localhost:4040",
        "subsonic.user=test-user",
        "subsonic.pass=test-pass",
        "subdonic.db.path=build/test-db/${random.uuid}.db"
})
@Import(TestBot.class)
class LibraryBrowserTests {
    @Autowired WebApplicationContext ctx;
    @Autowired SongCatalog catalog;
    @MockitoBean GuildAccess access;
    @MockitoBean SubsonicService subsonic;
    @MockitoBean PlayerService players;
    MockMvc mvc;

    @BeforeEach
    void setUp() {
        mvc = MockMvcBuilders.webAppContextSetup(ctx).apply(springSecurity()).build();
    }

    private static RequestPostProcessor user(String id) {
        return oauth2Login().attributes(a -> a.putAll(Map.of("id", id, "username", "tester"))).oauth2User(
                new DefaultOAuth2User(List.of(), Map.of("id", id, "username", "tester"), "id"));
    }

    private static PlayerService.PlayerState connectedState() {
        return new PlayerService.PlayerState(true, false, null, 0, false, 45, 45, false, List.of(),
                true, true, "Music", "Music");
    }

    @Test
    void libraryEndpointsRequireAuthAndGuildAccess() throws Exception {
        mvc.perform(get("/web/api/guilds/7/library/artists")).andExpect(status().isUnauthorized());
        mvc.perform(get("/web/api/guilds/7/library/albums")).andExpect(status().isUnauthorized());
        mvc.perform(get("/web/api/guilds/7/library/folders")).andExpect(status().isUnauthorized());

        when(access.hasGuildAccess(42L, 7L)).thenReturn(false);
        mvc.perform(get("/web/api/guilds/7/library/artists").with(user("42"))).andExpect(status().isForbidden());
        mvc.perform(get("/web/api/guilds/7/library/albums").with(user("42"))).andExpect(status().isForbidden());
        mvc.perform(get("/web/api/guilds/7/library/folders").with(user("42"))).andExpect(status().isForbidden());
        mvc.perform(get("/web/api/guilds/7/library/search").param("q", "test").with(user("42"))).andExpect(status().isForbidden());
    }

    @Test
    void libraryEndpointsValidateInputs() throws Exception {
        when(access.hasGuildAccess(42L, 7L)).thenReturn(true);
        mvc.perform(get("/web/api/guilds/7/library/search").param("q", "   ").with(user("42")))
                .andExpect(status().isBadRequest());
        mvc.perform(get("/web/api/guilds/7/library/albums").param("type", "bogus").with(user("42")))
                .andExpect(status().isBadRequest());
        mvc.perform(get("/web/api/guilds/7/library/artists/bad..id").with(user("42")))
                .andExpect(status().isBadRequest());
        mvc.perform(get("/web/api/guilds/7/library/albums/bad id!").with(user("42")))
                .andExpect(status().isBadRequest());
        mvc.perform(get("/web/api/guilds/7/library/directories/..").with(user("42")))
                .andExpect(status().isBadRequest());
    }

    @Test
    void browseArtistsAlbumsFoldersAndRichSearch() throws Exception {
        when(access.hasGuildAccess(42L, 7L)).thenReturn(true);

        var artist = new LibraryDtos.ArtistSummary("ar-1", "Lemon Demon", 2, "art-ar1");
        var album = new LibraryDtos.AlbumSummary("al-1", "Spirit Phone", "Lemon Demon", "ar-1", 2016, 14, 3200, "art-al1");
        var song1 = new Song("Lifetime Achievement Award", "Lemon Demon", "Spirit Phone", "2016", "s-1", 367, "art-al1");
        var song2 = new Song("Touch-Tone Telephone", "Lemon Demon", "Spirit Phone", "2016", "s-2", 283, "art-al1");

        when(subsonic.getArtists()).thenReturn(List.of(new LibraryDtos.ArtistIndex("L", List.of(artist))));
        when(subsonic.getArtist("ar-1")).thenReturn(new LibraryDtos.ArtistDetail("ar-1", "Lemon Demon", "art-ar1", List.of(album)));
        when(subsonic.getAlbumList(AlbumListType.NEWEST, 20, 0)).thenReturn(List.of(album));
        when(subsonic.getAlbum("al-1")).thenReturn(new LibraryDtos.AlbumDetail("al-1", "Spirit Phone", "Lemon Demon", "ar-1", 2016, "art-al1", List.of(song1, song2)));
        when(subsonic.getMusicFolders()).thenReturn(List.of(new LibraryDtos.MusicFolderInfo(1, "Music")));
        when(subsonic.getIndexes(1)).thenReturn(List.of(new LibraryDtos.FolderIndex("L", List.of(new LibraryDtos.DirectoryEntry("dir-1", "Lemon Demon", true, null)))));
        when(subsonic.getMusicDirectory("dir-1")).thenReturn(new LibraryDtos.DirectoryDetail("dir-1", null, "Lemon Demon", List.of(), List.of(song2)));
        when(subsonic.search3Full("lemon", 2, 0, 10, 10, 0)).thenReturn(
                new LibraryDtos.SearchResults(List.of(artist), List.of(album), List.of(song1, song2), 0, 2, true, 0, 10, false));
        when(subsonic.search3Full("spirit", 0, 0, 0, 40, 0)).thenReturn(
                new LibraryDtos.SearchResults(List.of(), List.of(album), List.of(), 0, 0, false, 0, 40, true));

        mvc.perform(get("/web/api/guilds/7/library/artists").with(user("42")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].name").value("L"))
                .andExpect(jsonPath("$[0].artists[0].id").value("ar-1"));

        mvc.perform(get("/web/api/guilds/7/library/artists/ar-1").with(user("42")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.albums[0].id").value("al-1"));

        mvc.perform(get("/web/api/guilds/7/library/albums").param("type", "newest").param("size", "20").with(user("42")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].name").value("Spirit Phone"));

        mvc.perform(get("/web/api/guilds/7/library/albums/al-1").with(user("42")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.songs.length()").value(2));

        mvc.perform(get("/web/api/guilds/7/library/folders").with(user("42")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].name").value("Music"));

        mvc.perform(get("/web/api/guilds/7/library/indexes").param("folderId", "1").with(user("42")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].entries[0].id").value("dir-1"));

        mvc.perform(get("/web/api/guilds/7/library/directories/dir-1").with(user("42")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.songs[0].id").value("s-2"));

        mvc.perform(get("/web/api/guilds/7/library/search").param("q", "lemon").param("songCount", "2").with(user("42")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.artists[0].id").value("ar-1"))
                .andExpect(jsonPath("$.albums[0].id").value("al-1"))
                .andExpect(jsonPath("$.songs.length()").value(2))
                .andExpect(jsonPath("$.hasMoreSongs").value(true))
                .andExpect(jsonPath("$.hasMoreAlbums").value(false));

        mvc.perform(get("/web/api/guilds/7/library/search")
                        .param("q", "spirit")
                        .param("songCount", "0")
                        .param("artistCount", "0")
                        .param("albumCount", "40")
                        .param("albumOffset", "0")
                        .with(user("42")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.albums[0].id").value("al-1"))
                .andExpect(jsonPath("$.hasMoreAlbums").value(true));
    }

    @Test
    void batchQueueEnforcesVoiceChannelAndPrivilegeLimits() throws Exception {
        List<Song> albumSongs = IntStream.rangeClosed(1, 8)
                .mapToObj(i -> new Song("Track " + i, "Artist", "Album", "2024", "batch-s-" + i, 180, null))
                .toList();
        catalog.remember(albumSongs);
        String jsonIds = "{\"songIds\":[" + String.join(",", albumSongs.stream().map(s -> "\"" + s.id() + "\"").toList()) + "]}";

        when(access.hasGuildAccess(42L, 7L)).thenReturn(true);
        when(players.state(any(GuildAudioManager.class), any())).thenReturn(connectedState());

        // Not in same voice channel -> 403
        when(access.inSameVoiceChannel(42L, 7L)).thenReturn(false);
        mvc.perform(post("/web/api/guilds/7/queue/batch").with(user("42")).with(csrf())
                        .contentType("application/json").content(jsonIds))
                .andExpect(status().isForbidden());

        // In same voice channel, unprivileged user -> capped at 5
        when(access.inSameVoiceChannel(42L, 7L)).thenReturn(true);
        when(access.isPrivileged(42L, 7L)).thenReturn(false);
        mvc.perform(post("/web/api/guilds/7/queue/batch").with(user("42")).with(csrf())
                        .contentType("application/json").content(jsonIds))
                .andExpect(status().isAccepted())
                .andExpect(jsonPath("$.queued").value(5))
                .andExpect(jsonPath("$.skipped").value(3))
                .andExpect(jsonPath("$.limit").value(5));
        verify(players, times(5)).enqueue(any(Song.class), eq(Snowflake.of(7L)));

        // Privileged user -> queues all 8
        when(access.isPrivileged(99L, 7L)).thenReturn(true);
        when(access.hasGuildAccess(99L, 7L)).thenReturn(true);
        when(access.inSameVoiceChannel(99L, 7L)).thenReturn(true);
        mvc.perform(post("/web/api/guilds/7/queue/batch").with(user("99")).with(csrf())
                        .contentType("application/json").content(jsonIds))
                .andExpect(status().isAccepted())
                .andExpect(jsonPath("$.queued").value(8))
                .andExpect(jsonPath("$.skipped").value(0));
        verify(players, times(13)).enqueue(any(Song.class), eq(Snowflake.of(7L)));

        // Unknown song IDs -> 404
        mvc.perform(post("/web/api/guilds/7/queue/batch").with(user("99")).with(csrf())
                        .contentType("application/json").content("{\"songIds\":[\"never-seen\"]}"))
                .andExpect(status().isNotFound());
    }
}
