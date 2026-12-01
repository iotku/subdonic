package net.iotku.subdonic.web;

import discord4j.common.util.Snowflake;
import net.iotku.subdonic.bot.GuildAudioManager;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.core.user.OAuth2User;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

import java.util.List;

@RestController
@RequestMapping("/web/api")
public class WebApiController {
    private static final Logger log = LoggerFactory.getLogger(WebApiController.class);

    public record Me(String id, String name, boolean botAdmin) {}
    public record SeekRequest(long positionMs) {}
    public record VolumeRequest(int volume) {}

    private final GuildAccess access;
    private final PlayerService players;

    public WebApiController(GuildAccess access, PlayerService players) {
        this.access = access;
        this.players = players;
    }

    private static long userId(OAuth2User user) {
        return Long.parseLong(user.getName());
    }

    private GuildAudioManager authorize(OAuth2User user, long guildId, String action) {
        if (!access.canControl(userId(user), guildId)) {
            log.warn("web: DENIED user={} guild={} action={}", user.getName(), guildId, action);
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "No access to this guild");
        }
        log.info("web: user={} guild={} action={}", user.getName(), guildId, action);
        return GuildAudioManager.of(Snowflake.of(guildId));
    }

    @GetMapping("/me")
    public Me me(@AuthenticationPrincipal OAuth2User user) {
        String name = user.getAttribute("global_name");
        if (name == null) name = user.getAttribute("username");
        return new Me(user.getName(), name, access.isBotAdmin(userId(user)));
    }

    @GetMapping("/guilds")
    public List<GuildAccess.GuildInfo> guilds(@AuthenticationPrincipal OAuth2User user) {
        return access.accessibleGuilds(userId(user));
    }

    @GetMapping("/guilds/{guildId}/player")
    public PlayerService.PlayerState state(@AuthenticationPrincipal OAuth2User user, @PathVariable long guildId) {
        if (!access.canControl(userId(user), guildId)) throw new ResponseStatusException(HttpStatus.FORBIDDEN);
        return players.state(GuildAudioManager.of(Snowflake.of(guildId)));
    }

    @PostMapping("/guilds/{guildId}/player/{action:pause|resume|clear|next|previous}")
    public PlayerService.PlayerState control(@AuthenticationPrincipal OAuth2User user, @PathVariable long guildId,
                                             @PathVariable String action) {
        GuildAudioManager m = authorize(user, guildId, action);
        switch (action) {
            case "pause" -> players.pause(m);
            case "resume" -> players.resume(m);
            case "clear" -> players.clear(m);
            case "next" -> players.next(m);
            case "previous" -> players.previous(m);
            default -> throw new ResponseStatusException(HttpStatus.BAD_REQUEST);
        }
        return players.state(m);
    }

    @PostMapping("/guilds/{guildId}/player/seek")
    public PlayerService.PlayerState seek(@AuthenticationPrincipal OAuth2User user, @PathVariable long guildId,
                                          @RequestBody SeekRequest req) {
        GuildAudioManager m = authorize(user, guildId, "seek");
        if (!players.seek(m, req.positionMs())) throw new ResponseStatusException(HttpStatus.CONFLICT, "Nothing seekable is playing");
        return players.state(m);
    }

    @PostMapping("/guilds/{guildId}/player/volume")
    public PlayerService.PlayerState volume(@AuthenticationPrincipal OAuth2User user, @PathVariable long guildId,
                                            @RequestBody VolumeRequest req) {
        GuildAudioManager m = authorize(user, guildId, "volume");
        players.volume(m, req.volume());
        return players.state(m);
    }
}
