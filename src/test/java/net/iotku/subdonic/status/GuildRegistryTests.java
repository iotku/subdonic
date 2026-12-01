package net.iotku.subdonic.status;

import net.iotku.subdonic.api.v1.dto.DiscordGuild;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

@DisplayName("Guild Registry Tests")
class GuildRegistryTests {
    // Larger than 2^53, as real snowflakes are
    private static final String GUILD_ID = "1234567890123456789";

    private GuildRegistry registry;

    @BeforeEach
    void setUp() {
        registry = new GuildRegistry();
    }

    @Test
    @DisplayName("Re-adding a guild with changed details replaces it rather than duplicating")
    void upsertReplacesExistingEntry() {
        registry.upsert(new DiscordGuild(GUILD_ID, "Old Name", 10));
        registry.upsert(new DiscordGuild(GUILD_ID, "New Name", 12));

        assertEquals(1, registry.list().size());
        DiscordGuild guild = registry.list().iterator().next();
        assertEquals("New Name", guild.name());
        assertEquals(12, guild.memberCount());
    }

    @Test
    @DisplayName("Removing by id works even after the guild's details changed")
    void removeById() {
        registry.upsert(new DiscordGuild(GUILD_ID, "Old Name", 10));
        registry.upsert(new DiscordGuild(GUILD_ID, "New Name", 12));

        assertTrue(registry.remove(GUILD_ID));
        assertTrue(registry.list().isEmpty());
        assertFalse(registry.remove(GUILD_ID));
    }

    @Test
    @DisplayName("Guild ids keep full snowflake precision")
    void idKeepsPrecision() {
        registry.upsert(new DiscordGuild(GUILD_ID, "Guild", 1));
        assertEquals(GUILD_ID, registry.list().iterator().next().id());
    }

    @Test
    @DisplayName("List is read-only")
    void listIsReadOnly() {
        registry.upsert(new DiscordGuild(GUILD_ID, "Guild", 1));
        assertThrows(UnsupportedOperationException.class, () -> registry.list().clear());
    }
}
