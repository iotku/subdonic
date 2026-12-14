package net.iotku.subdonic.admin;

import net.iotku.subdonic.bot.TestBot;
import net.iotku.subdonic.web.GuildAccess;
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

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.oauth2Login;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest(properties = {
        "discord.token=test-token",
        "subsonic.url=http://localhost:4040",
        "subsonic.user=test-user",
        "subsonic.pass=test-pass",
        "subdonic.db.path=build/test-db/${random.uuid}.db",
        "subdonic.abuse.actions-per-minute=3"
})
@Import(TestBot.class)
class AdminTests {
    static final long ADMIN = 1, USER = 2, GUILD = 7;

    @Autowired WebApplicationContext ctx;
    @Autowired UsageLog usage;
    @Autowired BanList bans;
    @MockitoBean GuildAccess access;
    MockMvc mvc;

    @BeforeEach
    void setUp() {
        mvc = MockMvcBuilders.webAppContextSetup(ctx).apply(springSecurity()).build();
        when(access.isBotAdmin(ADMIN)).thenReturn(true);
        when(access.hasGuildAccess(USER, GUILD)).thenReturn(true);
        when(access.inSameVoiceChannel(USER, GUILD)).thenReturn(true);
        bans.unban(BanList.Kind.USER, USER);
        bans.unban(BanList.Kind.GUILD, GUILD);
    }

    private static RequestPostProcessor as(long id) {
        return oauth2Login().oauth2User(new DefaultOAuth2User(List.of(),
                Map.of("id", String.valueOf(id), "username", "u" + id), "id"));
    }

    @Test
    void adminEndpointsAreBotOwnerOnly() throws Exception {
        mvc.perform(get("/web/api/admin/overview").with(as(USER))).andExpect(status().isForbidden());
        mvc.perform(get("/web/api/admin/bans").with(as(USER))).andExpect(status().isForbidden());
        mvc.perform(post("/web/api/admin/bans").with(as(USER)).with(csrf()).contentType("application/json")
                .content("{\"kind\":\"user\",\"id\":\"2\"}")).andExpect(status().isForbidden());
        mvc.perform(get("/web/api/admin/overview")).andExpect(status().isUnauthorized());
        mvc.perform(get("/web/api/admin/overview").with(as(ADMIN))).andExpect(status().isOk())
                .andExpect(jsonPath("$.system.guilds").value(0));
    }

    @Test
    void bannedUserIsBlockedAndLoggedUntilUnbanned() throws Exception {
        mvc.perform(post("/web/api/admin/bans").with(as(ADMIN)).with(csrf()).contentType("application/json")
                        .content("{\"kind\":\"user\",\"id\":\"2\",\"reason\":\"spam\"}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$[0].id").value(2));

        mvc.perform(post("/web/api/guilds/7/player/pause").with(as(USER)).with(csrf())).andExpect(status().isForbidden());
        mvc.perform(get("/web/api/guilds/7/player").with(as(USER))).andExpect(status().isForbidden());
        usage.flush();
        assertEquals(1, usage.recent("banned", false, 10).size());

        mvc.perform(delete("/web/api/admin/bans/user/2").with(as(ADMIN)).with(csrf())).andExpect(status().isOk());
        mvc.perform(post("/web/api/guilds/7/player/pause").with(as(USER)).with(csrf())).andExpect(status().isOk());
    }

    @Test
    void bannedGuildIsBlockedForEveryone() throws Exception {
        mvc.perform(post("/web/api/admin/bans").with(as(ADMIN)).with(csrf()).contentType("application/json")
                .content("{\"kind\":\"guild\",\"id\":\"7\"}")).andExpect(status().isOk());
        mvc.perform(post("/web/api/guilds/7/player/pause").with(as(USER)).with(csrf())).andExpect(status().isForbidden());
    }

    @Test
    void adminCannotBanSelfOrUseBadIds() throws Exception {
        mvc.perform(post("/web/api/admin/bans").with(as(ADMIN)).with(csrf()).contentType("application/json")
                .content("{\"kind\":\"user\",\"id\":\"1\"}")).andExpect(status().isBadRequest());
        mvc.perform(post("/web/api/admin/bans").with(as(ADMIN)).with(csrf()).contentType("application/json")
                .content("{\"kind\":\"nope\",\"id\":\"x\"}")).andExpect(status().isBadRequest());
        mvc.perform(delete("/web/api/admin/bans/user/999").with(as(ADMIN)).with(csrf())).andExpect(status().isNotFound());
    }

    @Test
    void actionsAreRateLimitedPerUserButNotForAdmin() throws Exception {
        long user = 3;
        when(access.hasGuildAccess(user, GUILD)).thenReturn(true);
        when(access.inSameVoiceChannel(user, GUILD)).thenReturn(true);
        for (int i = 0; i < 3; i++) {
            mvc.perform(post("/web/api/guilds/7/player/pause").with(as(user)).with(csrf())).andExpect(status().isOk());
        }
        mvc.perform(post("/web/api/guilds/7/player/pause").with(as(user)).with(csrf())).andExpect(status().isTooManyRequests());
        mvc.perform(get("/web/api/guilds/7/player").with(as(user))).andExpect(status().isOk()); // polling is exempt
        when(access.hasGuildAccess(ADMIN, GUILD)).thenReturn(true);
        when(access.inSameVoiceChannel(ADMIN, GUILD)).thenReturn(true);
        for (int i = 0; i < 5; i++) {
            mvc.perform(post("/web/api/guilds/7/player/pause").with(as(ADMIN)).with(csrf())).andExpect(status().isOk());
        }
        usage.flush();
        assertTrue(usage.recent("rate-limited", false, 10).size() >= 1);
    }

    @Test
    void banListSurvivesRestart() {
        bans.ban(BanList.Kind.USER, 555, "x", ADMIN);
        BanList reloaded = new BanList(ctx.getBean(org.springframework.jdbc.core.JdbcTemplate.class));
        assertTrue(reloaded.isUserBanned(555));
        bans.unban(BanList.Kind.USER, 555);
    }
}
