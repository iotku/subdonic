package net.iotku.subdonic.status;

import net.iotku.subdonic.api.v1.dto.DiscordGuild;
import org.springframework.stereotype.Service;

import java.util.Collection;
import java.util.Collections;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * In-memory registry of the guilds the bot is currently in, keyed by guild id.
 * <p>
 * Updated in-process by the bot from gateway events; the web API only reads it. Rebuilt from GUILD_CREATE events
 * after each login, so it doesn't need persisting.
 */
@Service
public class GuildRegistry {
    private final Map<String, DiscordGuild> guilds = new ConcurrentHashMap<>();

    /**
     * Add the guild, or replace its entry if already present (e.g. renamed, or re-sent on a new gateway session).
     */
    public void upsert(DiscordGuild guild) {
        guilds.put(guild.id(), guild);
    }

    /**
     * Remove the guild with this id.
     * @return true if it was present
     */
    public boolean remove(String guildId) {
        return guilds.remove(guildId) != null;
    }

    public Collection<DiscordGuild> list() {
        return Collections.unmodifiableCollection(guilds.values());
    }
}
