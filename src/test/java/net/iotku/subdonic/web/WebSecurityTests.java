package net.iotku.subdonic.web;

import net.iotku.subdonic.bot.TestBot;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.security.oauth2.core.user.OAuth2User;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;

import java.util.Map;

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
class WebSecurityTests {
    @Autowired WebApplicationContext ctx;
    @MockitoBean GuildAccess access;
    MockMvc mvc;

    @BeforeEach
    void setUp() {
        mvc = MockMvcBuilders.webAppContextSetup(ctx).apply(springSecurity()).build();
    }

    private static org.springframework.test.web.servlet.request.RequestPostProcessor user(String id) {
        return oauth2Login().attributes(a -> a.putAll(Map.of("id", id, "username", "tester"))).oauth2User(
                new org.springframework.security.oauth2.core.user.DefaultOAuth2User(
                        java.util.List.of(), Map.of("id", id, "username", "tester"), "id"));
    }

    @Test
    void apiRequiresLoginWith401() throws Exception {
        mvc.perform(get("/web/api/guilds")).andExpect(status().isUnauthorized());
    }

    @Test
    void staticPageIsPublic() throws Exception {
        mvc.perform(get("/")).andExpect(status().isOk());
    }

    @Test
    void internalApiOnlyFromLoopback() throws Exception {
        mvc.perform(get("/api/v1/status/guild/list")).andExpect(status().isOk());
        mvc.perform(get("/api/v1/status/guild/list").with(r -> { r.setRemoteAddr("203.0.113.9"); return r; }))
                .andExpect(status().is4xxClientError()); // 401: not loopback, and anonymous
        mvc.perform(get("/api/v1/status/guild/list").header("X-Forwarded-For", "203.0.113.9"))
                .andExpect(status().is4xxClientError());
    }

    @Test
    void meReportsAdminFlag() throws Exception {
        when(access.isBotAdmin(42L)).thenReturn(true);
        mvc.perform(get("/web/api/me").with(user("42")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.id").value("42"))
                .andExpect(jsonPath("$.botAdmin").value(true));
    }

    @Test
    void guildWithoutAccessIsForbidden() throws Exception {
        when(access.hasGuildAccess(42L, 7L)).thenReturn(false);
        mvc.perform(get("/web/api/guilds/7/player").with(user("42"))).andExpect(status().isForbidden());
        mvc.perform(post("/web/api/guilds/7/player/clear").with(user("42")).with(csrf())).andExpect(status().isForbidden());
        mvc.perform(post("/web/api/guilds/7/player/join").with(user("42")).with(csrf())).andExpect(status().isForbidden());
    }

    @Test
    void postWithoutCsrfIsRejected() throws Exception {
        when(access.hasGuildAccess(42L, 7L)).thenReturn(true);
        when(access.inSameVoiceChannel(42L, 7L)).thenReturn(true);
        mvc.perform(post("/web/api/guilds/7/player/pause").with(user("42"))).andExpect(status().isForbidden());
        mvc.perform(post("/web/api/guilds/7/player/join").with(user("42"))).andExpect(status().isForbidden());
    }

    @Test
    void controlRequiresSameVoiceChannelAsBot() throws Exception {
        when(access.hasGuildAccess(42L, 7L)).thenReturn(true);
        when(access.inSameVoiceChannel(42L, 7L)).thenReturn(false);
        when(access.voiceStatus(42L, 7L)).thenReturn(
                new GuildAccess.VoiceStatus(true, "Lounge", true, "Music", false));

        // Reading state is allowed for users with guild access and reports voice status
        mvc.perform(get("/web/api/guilds/7/player").with(user("42")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.inSameVoiceChannel").value(false))
                .andExpect(jsonPath("$.userInVoiceChannel").value(true))
                .andExpect(jsonPath("$.userVoiceChannelName").value("Lounge"))
                .andExpect(jsonPath("$.botVoiceChannelName").value("Music"));

        // Every playback and queue mutation is forbidden when not in the same voice channel
        mvc.perform(post("/web/api/guilds/7/player/pause").with(user("42")).with(csrf())).andExpect(status().isForbidden());
        mvc.perform(post("/web/api/guilds/7/player/resume").with(user("42")).with(csrf())).andExpect(status().isForbidden());
        mvc.perform(post("/web/api/guilds/7/player/clear").with(user("42")).with(csrf())).andExpect(status().isForbidden());
        mvc.perform(post("/web/api/guilds/7/player/next").with(user("42")).with(csrf())).andExpect(status().isForbidden());
        mvc.perform(post("/web/api/guilds/7/player/previous").with(user("42")).with(csrf())).andExpect(status().isForbidden());
        mvc.perform(post("/web/api/guilds/7/player/seek").with(user("42")).with(csrf())
                        .contentType("application/json").content("{\"positionMs\":1000}"))
                .andExpect(status().isForbidden());
        mvc.perform(post("/web/api/guilds/7/player/volume").with(user("42")).with(csrf())
                        .contentType("application/json").content("{\"volume\":50}"))
                .andExpect(status().isForbidden());
        mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete("/web/api/guilds/7/queue/abc")
                        .with(user("42")).with(csrf()))
                .andExpect(status().isForbidden());
        mvc.perform(post("/web/api/guilds/7/queue/abc/move").with(user("42")).with(csrf())
                        .contentType("application/json").content("{\"index\":0}"))
                .andExpect(status().isForbidden());
        mvc.perform(post("/web/api/guilds/7/queue").with(user("42")).with(csrf())
                        .contentType("application/json").content("{\"songId\":\"made-up\"}"))
                .andExpect(status().isForbidden());
    }

    @Test
    void joinVoiceChannelChecksRoleAndUserVoiceState() throws Exception {
        // Without login -> 401
        mvc.perform(post("/web/api/guilds/7/player/join").with(csrf())).andExpect(status().isUnauthorized());

        // Without guild access (not admin / no bot role) -> 403
        when(access.hasGuildAccess(42L, 7L)).thenReturn(false);
        mvc.perform(post("/web/api/guilds/7/player/join").with(user("42")).with(csrf()))
                .andExpect(status().isForbidden());

        // With guild access, but user not in a voice channel -> 409
        when(access.hasGuildAccess(42L, 7L)).thenReturn(true);
        when(access.joinUserVoiceChannel(42L, 7L)).thenReturn(GuildAccess.JoinResult.NOT_IN_VOICE);
        mvc.perform(post("/web/api/guilds/7/player/join").with(user("42")).with(csrf()))
                .andExpect(status().isConflict());

        // With guild access, join fails -> 502
        when(access.joinUserVoiceChannel(42L, 7L)).thenReturn(GuildAccess.JoinResult.FAILED);
        mvc.perform(post("/web/api/guilds/7/player/join").with(user("42")).with(csrf()))
                .andExpect(status().isBadGateway());

        // With guild access and user in a voice channel -> 200 with updated voice state
        when(access.joinUserVoiceChannel(42L, 7L)).thenReturn(GuildAccess.JoinResult.JOINED);
        when(access.voiceStatus(42L, 7L)).thenReturn(
                new GuildAccess.VoiceStatus(true, "General", true, "General", true));
        mvc.perform(post("/web/api/guilds/7/player/join").with(user("42")).with(csrf()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.inSameVoiceChannel").value(true))
                .andExpect(jsonPath("$.userVoiceChannelName").value("General"))
                .andExpect(jsonPath("$.botVoiceChannelName").value("General"));
    }

    @Test
    void authorizedUserControlsPlayer() throws Exception {
        when(access.hasGuildAccess(42L, 7L)).thenReturn(true);
        when(access.inSameVoiceChannel(42L, 7L)).thenReturn(true);
        mvc.perform(post("/web/api/guilds/7/player/pause").with(user("42")).with(csrf()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.paused").value(true));
        mvc.perform(post("/web/api/guilds/7/player/resume").with(user("42")).with(csrf()))
                .andExpect(jsonPath("$.paused").value(false));
        mvc.perform(post("/web/api/guilds/7/player/volume").with(user("42")).with(csrf())
                        .contentType("application/json").content("{\"volume\":500}"))
                .andExpect(jsonPath("$.volume").value(100));
        mvc.perform(post("/web/api/guilds/7/player/seek").with(user("42")).with(csrf())
                        .contentType("application/json").content("{\"positionMs\":1000}"))
                .andExpect(status().isConflict()); // nothing playing
    }

    @Test
    void queueEditEndpointsReturn404ForUnknownItems() throws Exception {
        when(access.hasGuildAccess(42L, 8L)).thenReturn(true);
        when(access.inSameVoiceChannel(42L, 8L)).thenReturn(true);
        mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete("/web/api/guilds/8/queue/nope")
                        .with(user("42")).with(csrf()))
                .andExpect(status().isNotFound());
        mvc.perform(post("/web/api/guilds/8/queue/nope/move").with(user("42")).with(csrf())
                        .contentType("application/json").content("{\"index\":0}"))
                .andExpect(status().isNotFound());
    }

    @Test
    void addRejectsSongsNotFromASearch() throws Exception {
        when(access.hasGuildAccess(42L, 8L)).thenReturn(true);
        when(access.inSameVoiceChannel(42L, 8L)).thenReturn(true);
        mvc.perform(post("/web/api/guilds/8/queue").with(user("42")).with(csrf())
                        .contentType("application/json").content("{\"songId\":\"made-up\"}"))
                .andExpect(status().isNotFound());
    }

    @Test
    void searchValidatesQueryAndAccess() throws Exception {
        when(access.hasGuildAccess(42L, 8L)).thenReturn(true);
        when(access.hasGuildAccess(42L, 9L)).thenReturn(false);
        mvc.perform(get("/web/api/guilds/8/search").param("q", "   ").with(user("42"))).andExpect(status().isBadRequest());
        mvc.perform(get("/web/api/guilds/8/search").param("q", "x".repeat(101)).with(user("42"))).andExpect(status().isBadRequest());
        mvc.perform(get("/web/api/guilds/9/search").param("q", "song").with(user("42"))).andExpect(status().isForbidden());
    }

    @Test
    void youtubeIsOffByDefault() throws Exception {
        when(access.hasGuildAccess(42L, 8L)).thenReturn(true);
        when(access.inSameVoiceChannel(42L, 8L)).thenReturn(true);
        mvc.perform(get("/web/api/me").with(user("42"))).andExpect(jsonPath("$.youtube").value(false));
        mvc.perform(get("/web/api/guilds/8/youtube/search").param("q", "song").with(user("42"))).andExpect(status().isNotFound());
        mvc.perform(post("/web/api/guilds/8/queue").with(user("42")).with(csrf())
                        .contentType("application/json").content("{\"songId\":\"dQw4w9WgXcQ\",\"source\":\"youtube\"}"))
                .andExpect(status().isNotFound());
        mvc.perform(get("/web/api/yt-art/dQw4w9WgXcQ").with(user("42"))).andExpect(status().isNotFound());
    }

    @Test
    void artRequiresLoginAndOnlyServesKnownIds() throws Exception {
        mvc.perform(get("/web/api/art/mf-123")).andExpect(status().isUnauthorized());
        mvc.perform(get("/web/api/art/mf-123").with(user("42"))).andExpect(status().isNotFound()); // never returned by a search
        mvc.perform(get("/web/api/art/..%2Fsecret").with(user("42"))).andExpect(status().is4xxClientError());
    }
}
