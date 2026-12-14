package net.iotku.subdonic.web;

import net.iotku.subdonic.api.v1.dto.Song;
import net.iotku.subdonic.bot.TestBot;
import net.iotku.subdonic.youtube.YoutubeService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.RequestPostProcessor;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;

import java.util.List;
import java.util.Map;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.oauth2Login;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** YouTube endpoints with YouTube enabled (the service itself is mocked: no network). */
@SpringBootTest(properties = {
        "discord.token=test-token",
        "subsonic.url=http://localhost:4040",
        "subsonic.user=test-user",
        "subsonic.pass=test-pass",
        "subdonic.db.path=build/test-db/${random.uuid}.db"
})
@Import(TestBot.class)
class YoutubeWebTests {
    @Autowired WebApplicationContext ctx;
    @Autowired SongCatalog catalog;
    @MockitoBean GuildAccess access;
    @MockitoBean YoutubeService youtube;
    MockMvc mvc;

    @BeforeEach
    void setUp() {
        mvc = MockMvcBuilders.webAppContextSetup(ctx).apply(springSecurity()).build();
        when(youtube.enabled()).thenReturn(true);
    }

    private static RequestPostProcessor user(String id) {
        return oauth2Login().oauth2User(new org.springframework.security.oauth2.core.user.DefaultOAuth2User(
                List.of(), Map.of("id", id, "username", "tester"), "id"));
    }

    private static Song video(String id) {
        return new Song("Title", "Channel", "YouTube", null, id, 200, id, Song.Source.YOUTUBE);
    }

    @Test
    void meReportsYoutube() throws Exception {
        when(youtube.maxLengthMinutes()).thenReturn(60);
        mvc.perform(get("/web/api/me").with(user("42")))
                .andExpect(jsonPath("$.youtube").value(true))
                .andExpect(jsonPath("$.youtubeMaxMinutes").value(60));
    }

    @Test
    void searchNeedsLoginAndAccessAndValidatesQuery() throws Exception {
        when(access.hasGuildAccess(42L, 8L)).thenReturn(true);
        when(access.hasGuildAccess(42L, 9L)).thenReturn(false);
        mvc.perform(get("/web/api/guilds/8/youtube/search").param("q", "song")).andExpect(status().isUnauthorized());
        mvc.perform(get("/web/api/guilds/9/youtube/search").param("q", "song").with(user("42"))).andExpect(status().isForbidden());
        mvc.perform(get("/web/api/guilds/8/youtube/search").param("q", " ").with(user("42"))).andExpect(status().isBadRequest());
        mvc.perform(get("/web/api/guilds/8/youtube/search").param("q", "x".repeat(201)).with(user("42"))).andExpect(status().isBadRequest());
        when(youtube.search("https://evil.example/x")).thenThrow(new IllegalArgumentException());
        mvc.perform(get("/web/api/guilds/8/youtube/search").param("q", "https://evil.example/x").with(user("42")))
                .andExpect(status().isBadRequest());
    }

    @Test
    void tooLongLinksAreABadRequest() throws Exception {
        when(access.hasGuildAccess(42L, 8L)).thenReturn(true);
        when(youtube.search("https://youtu.be/dQw4w9WgXcQ"))
                .thenThrow(new YoutubeService.TooLongException("Videos longer than 60 minutes can't be queued"));
        mvc.perform(get("/web/api/guilds/8/youtube/search").param("q", "https://youtu.be/dQw4w9WgXcQ").with(user("42")))
                .andExpect(status().isBadRequest())
                .andExpect(status().reason("Videos longer than 60 minutes can't be queued"));
    }

    @Test
    void searchReturnsVideos() throws Exception {
        when(access.hasGuildAccess(42L, 8L)).thenReturn(true);
        when(youtube.search("song")).thenReturn(List.of(video("dQw4w9WgXcQ")));
        mvc.perform(get("/web/api/guilds/8/youtube/search").param("q", "song").with(user("42")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].id").value("dQw4w9WgXcQ"))
                .andExpect(jsonPath("$[0].source").value("YOUTUBE"));
    }

    @Test
    void addRejectsVideosNotFromASearchAndUnknownSources() throws Exception {
        when(access.hasGuildAccess(42L, 8L)).thenReturn(true);
        when(access.inSameVoiceChannel(42L, 8L)).thenReturn(true);
        mvc.perform(post("/web/api/guilds/8/queue").with(user("42")).with(csrf())
                        .contentType("application/json").content("{\"songId\":\"aaaaaaaaaaa\",\"source\":\"youtube\"}"))
                .andExpect(status().isNotFound());
        mvc.perform(post("/web/api/guilds/8/queue").with(user("42")).with(csrf())
                        .contentType("application/json").content("{\"songId\":\"x\",\"source\":\"http\"}"))
                .andExpect(status().isBadRequest());
        verify(youtube, never()).enqueue(any(), any());
    }

    @Test
    void youtubeAndSubsonicIdsDoNotMix() throws Exception {
        when(access.hasGuildAccess(42L, 8L)).thenReturn(true);
        when(access.inSameVoiceChannel(42L, 8L)).thenReturn(true);
        catalog.remember(List.of(video("bbbbbbbbbbb")));
        // Known as a YouTube video, so not addable as a Subsonic song
        mvc.perform(post("/web/api/guilds/8/queue").with(user("42")).with(csrf())
                        .contentType("application/json").content("{\"songId\":\"bbbbbbbbbbb\"}"))
                .andExpect(status().isNotFound());
    }

    @Test
    void addNeedsCsrf() throws Exception {
        when(access.hasGuildAccess(42L, 8L)).thenReturn(true);
        when(access.inSameVoiceChannel(42L, 8L)).thenReturn(true);
        mvc.perform(post("/web/api/guilds/8/queue").with(user("42"))
                        .contentType("application/json").content("{\"songId\":\"bbbbbbbbbbb\",\"source\":\"youtube\"}"))
                .andExpect(status().isForbidden());
    }

    @Test
    void thumbnailsRejectBadIds() throws Exception {
        mvc.perform(get("/web/api/yt-art/dQw4w9WgXcQ")).andExpect(status().isUnauthorized());
        mvc.perform(get("/web/api/yt-art/dQw4w9WgXcQ").with(user("42"))).andExpect(status().isNotFound());
        mvc.perform(get("/web/api/yt-art/short").with(user("42"))).andExpect(status().is4xxClientError());
        mvc.perform(get("/web/api/yt-art/..%2F..%2Fsecret").with(user("42"))).andExpect(status().is4xxClientError());
    }
}
