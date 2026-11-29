package net.iotku.subdonic.api.v1;

import net.iotku.subdonic.api.v1.dto.DiscordGuild;
import net.iotku.subdonic.status.GuildRegistry;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.Collection;

/**
 * Read-only status endpoints. The bot updates {@link GuildRegistry} in-process, so nothing here accepts writes.
 */
@RestController
@RequestMapping("/api/v1/status")
public class StatusController {
    private final GuildRegistry guildRegistry;

    public StatusController(GuildRegistry guildRegistry) {
        this.guildRegistry = guildRegistry;
    }

    /**
     * List the guilds the bot is currently in
     * @return JSON list of DiscordGuild
     */
    @GetMapping("/guild/list")
    public Collection<DiscordGuild> list() {
        return guildRegistry.list();
    }
}
